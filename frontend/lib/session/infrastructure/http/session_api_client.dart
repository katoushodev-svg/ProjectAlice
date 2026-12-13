import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:http/http.dart' as http;

import '../../../app/app_configuration.dart';
import '../../../app/credential_store.dart';
import '../../application/model/issued_session.dart';
import 'session_api_exception.dart';

/// Issues a Human Session using only the stored Device Credential.
final class SessionApiClient {
  SessionApiClient({
    required AppConfiguration configuration,
    required http.Client client,
    required CredentialStore credentialStore,
  }) : this._(configuration, client, credentialStore);

  SessionApiClient._(this._configuration, this._client, this._credentialStore);

  static const int _responseLimit = 64 * 1024;

  final AppConfiguration _configuration;
  final http.Client _client;
  final CredentialStore _credentialStore;

  Uri get _sessionUri =>
      _configuration.baseUrl.resolve('/api/v1/security/sessions');

  Future<IssuedSession> issueSession() async {
    final deviceCredential = await _credentialStore.getDeviceCredential();
    if (deviceCredential == null || deviceCredential.isEmpty) {
      throw const DeviceCredentialNotFoundException();
    }

    late final http.Response response;
    try {
      response = await _client
          .post(
            _sessionUri,
            headers: <String, String>{
              'Accept': 'application/json',
              'Authorization': 'Bearer $deviceCredential',
            },
          )
          .timeout(_configuration.httpRequestTimeout);
    } on SocketException {
      throw const SessionApiNetworkException();
    } on TimeoutException {
      throw const SessionApiNetworkException();
    } on http.ClientException {
      throw const SessionApiNetworkException();
    }

    if (response.bodyBytes.length > _responseLimit) {
      throw const SessionApiProtocolException();
    }

    if (response.statusCode == HttpStatus.ok) {
      if (!_isJsonResponse(response.headers['content-type'])) {
        throw const SessionApiProtocolException();
      }
      final body = _decodeObject(response.bodyBytes);
      return _parseIssuedSession(body);
    }

    final body = _decodeObjectOrEmpty(response.bodyBytes);
    final code = body['code'] is String ? body['code'] as String : null;
    if (response.statusCode == HttpStatus.unauthorized &&
        code == 'DEVICE_AUTHENTICATION_REQUIRED') {
      throw const DeviceCredentialRejectedException();
    }
    if (response.statusCode == HttpStatus.conflict &&
        code == 'SESSION_LIMIT_REACHED') {
      throw const SessionLimitReachedException();
    }
    throw SessionApiBackendException(
      statusCode: response.statusCode,
      code: code,
      retryable: body['retryable'] is bool ? body['retryable'] as bool : null,
      recoveryAction: body['recoveryAction'] is String
          ? body['recoveryAction'] as String
          : null,
    );
  }

  static bool _isJsonResponse(String? contentType) =>
      contentType?.toLowerCase().split(';').first.trim() == 'application/json';

  static Map<String, Object?> _decodeObject(List<int> bytes) {
    final decoded = _tryDecodeObject(bytes);
    if (decoded != null) return decoded;
    throw const SessionApiProtocolException();
  }

  static Map<String, Object?> _decodeObjectOrEmpty(List<int> bytes) =>
      _tryDecodeObject(bytes) ?? const <String, Object?>{};

  static Map<String, Object?>? _tryDecodeObject(List<int> bytes) {
    try {
      final decoded = jsonDecode(utf8.decode(bytes));
      if (decoded is Map<String, dynamic>) return decoded;
    } on FormatException {
      // Report a protocol error without including response content.
    }
    return null;
  }

  static IssuedSession _parseIssuedSession(Map<String, Object?> json) {
    final sessionId = json['sessionId'];
    final token = json['token'];
    final rawExpiresAt = json['expiresAt'];
    if (sessionId is! String ||
        sessionId.isEmpty ||
        token is! String ||
        !RegExp(r'^[A-Za-z0-9_-]{43}$').hasMatch(token) ||
        rawExpiresAt is! String) {
      throw const SessionApiProtocolException();
    }

    final DateTime expiresAt;
    try {
      expiresAt = DateTime.parse(rawExpiresAt);
    } on FormatException {
      throw const SessionApiProtocolException();
    }

    return IssuedSession(
      sessionId: sessionId,
      token: token,
      expiresAt: expiresAt,
    );
  }
}
