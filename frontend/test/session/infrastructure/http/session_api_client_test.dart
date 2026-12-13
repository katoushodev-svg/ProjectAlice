import 'dart:convert';

import 'package:alice/app/app_configuration.dart';
import 'package:alice/app/app_providers.dart';
import 'package:alice/app/credential_store.dart';
import 'package:alice/session/application/model/issued_session.dart';
import 'package:alice/session/infrastructure/http/session_api_client.dart';
import 'package:alice/session/infrastructure/http/session_api_exception.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';

final _credential = List.filled(43, 'd').join();
final _token = List.filled(43, 's').join();

AppConfiguration _configuration() => AppConfiguration.fromRaw(
  rawBaseUrl: 'http://127.0.0.1:8080',
  allowLocalHttp: true,
);

void main() {
  test(
    'issues a session with device Authorization and parses typed response',
    () async {
      final client = MockClient((request) async {
        expect(request.method, 'POST');
        expect(request.url.path, '/api/v1/security/sessions');
        expect(request.body, isEmpty);
        expect(request.headers['authorization'], 'Bearer $_credential');
        expect(request.headers['accept'], 'application/json');
        expect(request.headers.containsKey('x-alice-human-session'), isFalse);
        expect(request.headers.containsKey('content-type'), isFalse);

        return http.Response(
          jsonEncode({
            'sessionId': '3fdf1e87-591f-45af-8126-e00e3c06a007',
            'token': _token,
            'expiresAt': '2026-12-09T10:30:00Z',
          }),
          200,
          headers: {'content-type': 'application/json'},
        );
      });
      final api = SessionApiClient(
        configuration: _configuration(),
        client: client,
        credentialStore: _FakeCredentialStore(_credential),
      );

      final result = await api.issueSession();

      expect(result, isA<IssuedSession>());
      expect(result.sessionId, '3fdf1e87-591f-45af-8126-e00e3c06a007');
      expect(result.token, _token);
      expect(result.expiresAt, DateTime.utc(2026, 12, 9, 10, 30));
      expect(result.toString(), isNot(contains(_token)));
    },
  );

  test(
    'does not send a request when the device credential is missing',
    () async {
      final client = MockClient((request) async {
        fail('No request should be sent without a Device Credential');
      });
      final api = SessionApiClient(
        configuration: _configuration(),
        client: client,
        credentialStore: _FakeCredentialStore(null),
      );

      await expectLater(
        api.issueSession(),
        throwsA(isA<DeviceCredentialNotFoundException>()),
      );
    },
  );

  test('maps rejected credentials to a typed backend error', () async {
    final api = SessionApiClient(
      configuration: _configuration(),
      client: MockClient(
        (_) async => _problem(401, 'DEVICE_AUTHENTICATION_REQUIRED'),
      ),
      credentialStore: _FakeCredentialStore(_credential),
    );

    await expectLater(
      api.issueSession(),
      throwsA(isA<DeviceCredentialRejectedException>()),
    );
  });

  test(
    'maps session limit and authority outage with backend details',
    () async {
      final limited = SessionApiClient(
        configuration: _configuration(),
        client: MockClient((_) async => _problem(409, 'SESSION_LIMIT_REACHED')),
        credentialStore: _FakeCredentialStore(_credential),
      );
      await expectLater(
        limited.issueSession(),
        throwsA(isA<SessionLimitReachedException>()),
      );

      final unavailable = SessionApiClient(
        configuration: _configuration(),
        client: MockClient(
          (_) async => http.Response(
            jsonEncode({
              'status': 503,
              'code': 'SECURITY_AUTHORITY_5030',
              'retryable': true,
              'recoveryAction': 'RETRY_LATER',
            }),
            503,
            headers: {'content-type': 'application/problem+json'},
          ),
        ),
        credentialStore: _FakeCredentialStore(_credential),
      );

      await expectLater(
        unavailable.issueSession(),
        throwsA(
          isA<SessionApiBackendException>()
              .having((error) => error.statusCode, 'statusCode', 503)
              .having((error) => error.code, 'code', 'SECURITY_AUTHORITY_5030')
              .having((error) => error.retryable, 'retryable', true)
              .having(
                (error) => error.recoveryAction,
                'recoveryAction',
                'RETRY_LATER',
              ),
        ),
      );
    },
  );

  test(
    'rejects malformed success responses without exposing response data',
    () async {
      final api = SessionApiClient(
        configuration: _configuration(),
        client: MockClient(
          (_) async => http.Response(
            jsonEncode({
              'sessionId': 'id',
              'token': 'not-a-token',
              'expiresAt': 'bad',
            }),
            200,
            headers: {'content-type': 'application/json'},
          ),
        ),
        credentialStore: _FakeCredentialStore(_credential),
      );

      await expectLater(
        api.issueSession(),
        throwsA(isA<SessionApiProtocolException>()),
      );
    },
  );

  test('provider constructs client using app configuration and shared dependencies', () {
    final container = ProviderContainer(
      overrides: [
        appConfigurationProvider.overrideWithValue(_configuration()),
        credentialStoreProvider.overrideWithValue(
          _FakeCredentialStore(_credential),
        ),
        httpClientFactoryProvider.overrideWithValue(
          () => MockClient((_) async => http.Response('', 500)),
        ),
      ],
    );
    addTearDown(container.dispose);

    expect(container.read(sessionApiClientProvider), isA<SessionApiClient>());
  });
}

http.Response _problem(int status, String code) => http.Response(
  jsonEncode({'status': status, 'code': code}),
  status,
  headers: {'content-type': 'application/problem+json'},
);

final class _FakeCredentialStore implements CredentialStore {
  const _FakeCredentialStore(this.deviceCredential);

  final String? deviceCredential;

  @override
  Future<String?> getDeviceCredential() async => deviceCredential;

  @override
  Future<void> saveDeviceCredential(String credential) async {}

  @override
  Future<void> deleteDeviceCredential() async {}

  @override
  Future<String?> getSessionToken() async => null;

  @override
  Future<DateTime?> getSessionExpiresAt() async => null;

  @override
  Future<void> saveSessionToken(
    String token, {
    required DateTime expiresAt,
  }) async {}

  @override
  Future<void> saveSessionExpiresAt(
    DateTime expiresAt, {
    required String token,
  }) async {}

  @override
  Future<void> deleteSessionToken() async {}

  @override
  Future<void> deleteSessionExpiresAt() async {}
}
