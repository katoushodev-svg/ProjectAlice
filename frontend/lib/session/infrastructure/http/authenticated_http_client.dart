import 'dart:async';
import 'dart:convert';

import 'package:http/http.dart' as http;

import '../../application/model/session_credential.dart';
import '../../application/session_manager.dart';

/// Adds Human Session authentication to Backend-protected API requests.
///
/// The wrapped client remains responsible for transport and lifecycle. This
/// client does not log request or response contents.
final class AuthenticatedHttpClient extends http.BaseClient {
  AuthenticatedHttpClient({
    required http.Client innerClient,
    required SessionManager sessionManager,
  }) : this._(innerClient, sessionManager);

  AuthenticatedHttpClient._(this._innerClient, this._sessionManager);

  static const _sessionHeader = 'X-Alice-Human-Session';
  static const _sessionIssuePath = '/api/v1/security/sessions';
  static const _problemBodyLimit = 64 * 1024;

  final http.Client _innerClient;
  final SessionManager _sessionManager;

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    if (_isSessionIssueRequest(request.url)) {
      _removeSessionHeader(request.headers);
      return _innerClient.send(request);
    }

    if (!_requiresSession(request.url.path)) {
      return _innerClient.send(request);
    }

    final replayable = await _snapshot(request);
    final session = await _sessionManager.getSession();
    final firstResponse = await _innerClient.send(
      _copyWithSession(replayable, session),
    );
    final inspected = await _inspectAuthenticationFailure(firstResponse);
    if (!inspected.isAuthenticationFailure) return inspected.response;

    await _sessionManager.invalidateSession(session);
    final refreshedSession = await _sessionManager.getSession();
    return _innerClient.send(_copyWithSession(replayable, refreshedSession));
  }

  static bool _isSessionIssueRequest(Uri uri) => uri.path == _sessionIssuePath;

  static bool _requiresSession(String path) =>
      path == '/api/v1/conversation' ||
      path.startsWith('/api/v1/conversation/') ||
      path == '/api/v1/memory-preferences' ||
      path.startsWith('/api/v1/memory-preferences/') ||
      path == '/api/v1/memory-backups/export' ||
      path == '/api/v1/security/sessions/current' ||
      path.startsWith('/api/v1/operations/');

  static Future<_ReplayableRequest> _snapshot(http.BaseRequest request) async {
    final List<int> bodyBytes;
    if (request is http.Request) {
      bodyBytes = request.bodyBytes;
    } else {
      final chunks = await request.finalize().toList();
      bodyBytes = chunks.expand((chunk) => chunk).toList(growable: false);
    }

    return _ReplayableRequest(
      method: request.method,
      url: request.url,
      headers: Map<String, String>.from(request.headers),
      bodyBytes: bodyBytes,
      followRedirects: request.followRedirects,
      maxRedirects: request.maxRedirects,
      persistentConnection: request.persistentConnection,
    );
  }

  static http.Request _copyWithSession(
    _ReplayableRequest request,
    SessionCredential session,
  ) {
    final headers = <String, String>{
      for (final entry in request.headers.entries)
        if (entry.key.toLowerCase() != _sessionHeader.toLowerCase())
          entry.key: entry.value,
    }..[_sessionHeader] = 'Bearer ${session.token}';
    return _copy(request, headers);
  }

  static void _removeSessionHeader(Map<String, String> headers) {
    final names = headers.keys
        .where((name) => name.toLowerCase() == _sessionHeader.toLowerCase())
        .toList(growable: false);
    for (final name in names) {
      headers.remove(name);
    }
  }

  static http.Request _copy(
    _ReplayableRequest request,
    Map<String, String> headers,
  ) => http.Request(request.method, request.url)
    ..headers.addAll(headers)
    ..bodyBytes = request.bodyBytes
    ..followRedirects = request.followRedirects
    ..maxRedirects = request.maxRedirects
    ..persistentConnection = request.persistentConnection;

  static Future<_AuthenticationInspection> _inspectAuthenticationFailure(
    http.StreamedResponse response,
  ) async {
    if (response.statusCode != 401 ||
        (response.contentLength != null &&
            response.contentLength! > _problemBodyLimit)) {
      return _AuthenticationInspection(response, false);
    }

    final iterator = StreamIterator<List<int>>(response.stream);
    final chunks = <List<int>>[];
    var length = 0;
    while (length <= _problemBodyLimit && await iterator.moveNext()) {
      final chunk = List<int>.of(iterator.current);
      chunks.add(chunk);
      length += chunk.length;
    }

    if (length > _problemBodyLimit) {
      return _AuthenticationInspection(
        _restoreResponse(
          response,
          _capturedAndRemaining(chunks, iterator),
          response.contentLength,
        ),
        false,
      );
    }

    final bytes = chunks.expand((chunk) => chunk).toList(growable: false);
    final isAuthenticationFailure =
        _problemCode(bytes) == 'SECURITY_AUTHENTICATION_4010';
    if (isAuthenticationFailure) {
      return _AuthenticationInspection(response, true);
    }

    return _AuthenticationInspection(
      _restoreResponse(response, Stream<List<int>>.value(bytes), bytes.length),
      false,
    );
  }

  static Stream<List<int>> _capturedAndRemaining(
    List<List<int>> chunks,
    StreamIterator<List<int>> iterator,
  ) async* {
    yield* Stream<List<int>>.fromIterable(chunks);
    while (await iterator.moveNext()) {
      yield iterator.current;
    }
  }

  static String? _problemCode(List<int> bytes) {
    try {
      final body = jsonDecode(utf8.decode(bytes));
      if (body is Map<String, dynamic> && body['code'] is String) {
        return body['code'] as String;
      }
    } on FormatException {
      // An unrecognized response is returned to the caller unchanged.
    }
    return null;
  }

  static http.StreamedResponse _restoreResponse(
    http.StreamedResponse response,
    Stream<List<int>> body,
    int? contentLength,
  ) => http.StreamedResponse(
    body,
    response.statusCode,
    contentLength: contentLength,
    request: response.request,
    headers: response.headers,
    isRedirect: response.isRedirect,
    persistentConnection: response.persistentConnection,
    reasonPhrase: response.reasonPhrase,
  );
}

final class _ReplayableRequest {
  const _ReplayableRequest({
    required this.method,
    required this.url,
    required this.headers,
    required this.bodyBytes,
    required this.followRedirects,
    required this.maxRedirects,
    required this.persistentConnection,
  });

  final String method;
  final Uri url;
  final Map<String, String> headers;
  final List<int> bodyBytes;
  final bool followRedirects;
  final int maxRedirects;
  final bool persistentConnection;
}

final class _AuthenticationInspection {
  const _AuthenticationInspection(this.response, this.isAuthenticationFailure);

  final http.StreamedResponse response;
  final bool isAuthenticationFailure;
}
