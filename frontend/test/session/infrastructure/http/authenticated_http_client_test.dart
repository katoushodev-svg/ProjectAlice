import 'dart:async';
import 'dart:convert';

import 'package:alice/app/app_configuration.dart';
import 'package:alice/app/credential_store.dart';
import 'package:alice/session/application/model/session_credential.dart';
import 'package:alice/session/application/session_clock.dart';
import 'package:alice/session/application/session_manager.dart';
import 'package:alice/session/infrastructure/http/authenticated_http_client.dart';
import 'package:alice/session/infrastructure/http/session_api_client.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';

final _deviceCredential = List.filled(43, 'd').join();
final _oldToken = List.filled(43, 'o').join();
final _newToken = List.filled(43, 'n').join();
final _now = DateTime.utc(2026, 12, 9, 12);
final _expiresAt = _now.add(const Duration(hours: 1));

AppConfiguration _configuration() => AppConfiguration.fromRaw(
  rawBaseUrl: 'http://127.0.0.1:8080',
  allowLocalHttp: true,
);

void main() {
  test('adds Session Header to protected requests', () async {
    final store = _FakeCredentialStore(sessionToken: _oldToken);
    final inner = MockClient((request) async {
      expect(request.url.path, '/api/v1/conversation');
      expect(request.headers['x-alice-human-session'], 'Bearer $_oldToken');
      expect(request.headers['authorization'], isNull);
      return http.Response('{}', 200);
    });
    final client = _client(inner, store);

    final response = await client.get(
      Uri.parse('http://127.0.0.1:8080/api/v1/conversation'),
      headers: {'x-alice-human-session': 'Bearer caller-supplied-token'},
    );

    expect(response.statusCode, 200);
  });

  test('does not attach Session Header to Session issuance requests', () async {
    final store = _FakeCredentialStore(sessionToken: _oldToken);
    final inner = MockClient((request) async {
      expect(request.url.path, '/api/v1/security/sessions');
      expect(request.headers['x-alice-human-session'], isNull);
      expect(request.headers['authorization'], 'Bearer $_deviceCredential');
      return http.Response('{}', 200);
    });
    final client = _client(inner, store);

    final response = await client.post(
      Uri.parse('http://127.0.0.1:8080/api/v1/security/sessions'),
      headers: {
        'Authorization': 'Bearer $_deviceCredential',
        'X-Alice-Human-Session': 'Bearer stale-session',
      },
    );

    expect(response.statusCode, 200);
    expect(store.sessionToken, _oldToken);
  });

  test('attaches Session Header to the Session revocation endpoint', () async {
    final store = _FakeCredentialStore(sessionToken: _oldToken);
    final inner = MockClient((request) async {
      expect(request.method, 'DELETE');
      expect(request.url.path, '/api/v1/security/sessions/current');
      expect(request.headers['x-alice-human-session'], 'Bearer $_oldToken');
      return http.Response('', 204);
    });

    final response = await _client(inner, store).delete(
      Uri.parse('http://127.0.0.1:8080/api/v1/security/sessions/current'),
    );

    expect(response.statusCode, 204);
  });

  test(
    'reissues Session and retries original request once on Session 401',
    () async {
      final store = _FakeCredentialStore(sessionToken: _oldToken);
      var protectedRequests = 0;
      var issuanceRequests = 0;
      final client = _client(
        MockClient((request) async {
          if (request.url.path == '/api/v1/security/sessions') {
            issuanceRequests++;
            expect(request.headers['x-alice-human-session'], isNull);
            return _issuedSession();
          }
          protectedRequests++;
          expect(request.body, jsonEncode({'content': 'hello'}));
          expect(request.headers['idempotency-key'], 'idem-test-key');
          if (request.headers['x-alice-human-session'] == 'Bearer $_oldToken') {
            return _session401();
          }
          expect(request.headers['x-alice-human-session'], 'Bearer $_newToken');
          return http.Response('ok', 200);
        }),
        store,
      );

      final response = await client.post(
        Uri.parse('http://127.0.0.1:8080/api/v1/conversation/messages'),
        headers: {
          'content-type': 'application/json',
          'idempotency-key': 'idem-test-key',
        },
        body: jsonEncode({'content': 'hello'}),
      );

      expect(response.statusCode, 200);
      expect(response.body, 'ok');
      expect(protectedRequests, 2);
      expect(issuanceRequests, 1);
      expect(store.sessionToken, _newToken);
      expect(store.deleteSessionCalls, 1);
    },
  );

  test('returns retry authentication failure without a second retry', () async {
    final store = _FakeCredentialStore(sessionToken: _oldToken);
    var protectedRequests = 0;
    final client = _client(
      MockClient((request) async {
        if (request.url.path == '/api/v1/security/sessions') {
          return _issuedSession();
        }
        protectedRequests++;
        return _session401();
      }),
      store,
    );

    final response = await client.get(
      Uri.parse('http://127.0.0.1:8080/api/v1/conversation'),
    );

    expect(response.statusCode, 401);
    expect(protectedRequests, 2);
    expect(store.deleteSessionCalls, 1);
  });

  test('does not invalidate Session for other HTTP errors', () async {
    final store = _FakeCredentialStore(sessionToken: _oldToken);
    final client = _client(
      MockClient(
        (_) async => http.Response(
          jsonEncode({'code': 'SOME_OTHER_401'}),
          401,
          headers: {'content-type': 'application/problem+json'},
        ),
      ),
      store,
    );

    final response = await client.get(
      Uri.parse('http://127.0.0.1:8080/api/v1/conversation'),
    );

    expect(response.statusCode, 401);
    expect(jsonDecode(response.body)['code'], 'SOME_OTHER_401');
    expect(store.sessionToken, _oldToken);
    expect(store.deleteSessionCalls, 0);
  });

  test(
    'does not invalidate Session for forbidden or network failures',
    () async {
      final store = _FakeCredentialStore(sessionToken: _oldToken);
      final forbiddenClient = _client(
        MockClient((_) async => http.Response('forbidden', 403)),
        store,
      );
      final forbidden = await forbiddenClient.get(
        Uri.parse('http://127.0.0.1:8080/api/v1/conversation'),
      );
      expect(forbidden.statusCode, 403);
      expect(store.sessionToken, _oldToken);
      expect(store.deleteSessionCalls, 0);

      final networkClient = _client(
        MockClient((_) => throw http.ClientException('offline')),
        store,
      );
      await expectLater(
        networkClient.get(
          Uri.parse('http://127.0.0.1:8080/api/v1/conversation'),
        ),
        throwsA(isA<http.ClientException>()),
      );
      expect(store.sessionToken, _oldToken);
      expect(store.deleteSessionCalls, 0);
    },
  );

  test(
    'coalesces simultaneous authentication failures into one issuance',
    () async {
      final store = _FakeCredentialStore(sessionToken: _oldToken);
      final bothInitialRequests = Completer<void>();
      var initialRequests = 0;
      var issuanceRequests = 0;
      final client = _client(
        MockClient((request) async {
          if (request.url.path == '/api/v1/security/sessions') {
            issuanceRequests++;
            return _issuedSession();
          }
          final sessionHeader = request.headers['x-alice-human-session'];
          if (sessionHeader == 'Bearer $_oldToken') {
            initialRequests++;
            if (initialRequests == 2) bothInitialRequests.complete();
            await bothInitialRequests.future;
            return _session401();
          }
          expect(sessionHeader, 'Bearer $_newToken');
          return http.Response('{}', 200);
        }),
        store,
      );

      final uri = Uri.parse('http://127.0.0.1:8080/api/v1/conversation');
      final results = await Future.wait([client.get(uri), client.get(uri)]);

      expect(results.map((response) => response.statusCode), [200, 200]);
      expect(initialRequests, 2);
      expect(issuanceRequests, 1);
      expect(store.deleteSessionCalls, 1);
      expect(store.sessionToken, _newToken);
    },
  );

  test('Session token is redacted from model diagnostics', () {
    final session = SessionCredential(token: _oldToken, expiresAt: _expiresAt);
    expect(session.toString(), isNot(contains(_oldToken)));
  });
}

AuthenticatedHttpClient _client(http.Client inner, _FakeCredentialStore store) {
  final sessionApi = SessionApiClient(
    configuration: _configuration(),
    client: inner,
    credentialStore: store,
  );
  final manager = SessionManager(
    credentialStore: store,
    sessionApiClient: sessionApi,
    clock: _FixedClock(_now),
  );
  return AuthenticatedHttpClient(innerClient: inner, sessionManager: manager);
}

http.Response _session401() => http.Response.bytes(
  utf8.encode(
    jsonEncode({
      'status': 401,
      'code': 'SECURITY_AUTHENTICATION_4010',
      'detail': '有効なSessionが必要です。',
    }),
  ),
  401,
  headers: {'content-type': 'application/problem+json'},
);

http.Response _issuedSession() => http.Response(
  jsonEncode({
    'sessionId': '31a744f8-e902-4e03-930f-02f0eb6621a8',
    'token': _newToken,
    'expiresAt': _expiresAt.toIso8601String(),
  }),
  200,
  headers: {'content-type': 'application/json'},
);

final class _FixedClock implements SessionClock {
  const _FixedClock(this.value);

  final DateTime value;

  @override
  DateTime now() => value;
}

final class _FakeCredentialStore implements CredentialStore {
  _FakeCredentialStore({String? sessionToken})
    : sessionToken = sessionToken ?? _oldToken;

  String? deviceCredential = _deviceCredential;
  String? sessionToken;
  DateTime? sessionExpiresAt = _expiresAt;
  int deleteSessionCalls = 0;

  @override
  Future<String?> getDeviceCredential() async => deviceCredential;

  @override
  Future<void> saveDeviceCredential(String credential) async {
    deviceCredential = credential;
  }

  @override
  Future<void> deleteDeviceCredential() async {
    deviceCredential = null;
  }

  @override
  Future<String?> getSessionToken() async => sessionToken;

  @override
  Future<DateTime?> getSessionExpiresAt() async => sessionExpiresAt;

  @override
  Future<void> saveSessionToken(
    String token, {
    required DateTime expiresAt,
  }) async {
    sessionToken = token;
    sessionExpiresAt = expiresAt;
  }

  @override
  Future<void> saveSessionExpiresAt(
    DateTime expiresAt, {
    required String token,
  }) async {
    await saveSessionToken(token, expiresAt: expiresAt);
  }

  @override
  Future<void> deleteSessionToken() async {
    deleteSessionCalls++;
    sessionToken = null;
    sessionExpiresAt = null;
  }

  @override
  Future<void> deleteSessionExpiresAt() => deleteSessionToken();
}
