import 'dart:async';
import 'dart:convert';

import 'package:alice/app/app_configuration.dart';
import 'package:alice/app/app_providers.dart';
import 'package:alice/app/credential_store.dart';
import 'package:alice/session/application/model/session_credential.dart';
import 'package:alice/session/application/session_clock.dart';
import 'package:alice/session/application/session_manager.dart';
import 'package:alice/session/infrastructure/http/session_api_client.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';

final _deviceCredential = List.filled(43, 'd').join();
final _issuedToken = List.filled(43, 's').join();
final _existingToken = List.filled(43, 'x').join();
final _now = DateTime.utc(2026, 12, 9, 12);
final _futureExpiry = _now.add(const Duration(hours: 1));

AppConfiguration _configuration() => AppConfiguration.fromRaw(
  rawBaseUrl: 'http://127.0.0.1:8080',
  allowLocalHttp: true,
);

void main() {
  test('reuses a valid stored Session without issuing another one', () async {
    final store = _FakeCredentialStore(
      sessionToken: _existingToken,
      sessionExpiresAt: _futureExpiry,
    );
    final manager = _manager(
      store,
      MockClient((_) async {
        fail('A valid stored Session should be reused');
      }),
    );

    final result = await manager.getSession();

    expect(result, isA<SessionCredential>());
    expect(result.token, _existingToken);
    expect(result.expiresAt, _futureExpiry);
    expect(store.deleteSessionCalls, 0);
    expect(store.saveSessionCalls, 0);
  });

  test('issues and stores a Session when none is registered', () async {
    final store = _FakeCredentialStore();
    var requests = 0;
    final manager = _manager(
      store,
      MockClient((request) async {
        requests++;
        expect(request.headers['authorization'], 'Bearer $_deviceCredential');
        return _issuedResponse();
      }),
    );

    final result = await manager.getSession();

    expect(requests, 1);
    expect(result.token, _issuedToken);
    expect(result.expiresAt, _futureExpiry);
    expect(store.sessionToken, _issuedToken);
    expect(store.sessionExpiresAt, _futureExpiry);
  });

  test('reissues an expired Session after deleting the stale pair', () async {
    final store = _FakeCredentialStore(
      sessionToken: _existingToken,
      sessionExpiresAt: _now.subtract(const Duration(seconds: 1)),
    );
    var requests = 0;
    final manager = _manager(
      store,
      MockClient((_) async {
        requests++;
        return _issuedResponse();
      }),
    );

    final result = await manager.getSession();

    expect(requests, 1);
    expect(store.deleteSessionCalls, 1);
    expect(store.sessionToken, _issuedToken);
    expect(store.sessionExpiresAt, _futureExpiry);
    expect(result.token, _issuedToken);
  });

  test('single-flights concurrent callers into one issuance request', () async {
    final store = _FakeCredentialStore();
    final requestStarted = Completer<void>();
    final response = Completer<http.Response>();
    var requests = 0;
    final manager = _manager(
      store,
      MockClient((_) {
        requests++;
        if (!requestStarted.isCompleted) requestStarted.complete();
        return response.future;
      }),
    );

    final first = manager.getSession();
    final second = manager.getSession();
    expect(identical(first, second), isTrue);
    await requestStarted.future;
    response.complete(_issuedResponse());

    final sessions = await Future.wait([first, second]);

    expect(requests, 1);
    expect(identical(sessions[0], sessions[1]), isTrue);
    expect(sessions.first.token, _issuedToken);
  });

  test(
    'reports an unregistered Device Credential without deleting it',
    () async {
      final store = _FakeCredentialStore(withDeviceCredential: false);
      final manager = _manager(
        store,
        MockClient((_) async {
          fail('No request should be sent without a Device Credential');
        }),
      );

      await expectLater(
        manager.getSession(),
        throwsA(isA<DeviceCredentialNotFoundException>()),
      );
      expect(store.deviceCredential, isNull);
      expect(store.deleteDeviceCalls, 0);
    },
  );

  test(
    'propagates DEVICE_AUTHENTICATION_REQUIRED without deleting credential',
    () async {
      final store = _FakeCredentialStore();
      final manager = _manager(
        store,
        MockClient(
          (_) async => _problem(401, 'DEVICE_AUTHENTICATION_REQUIRED'),
        ),
      );

      await expectLater(
        manager.getSession(),
        throwsA(isA<DeviceCredentialRejectedException>()),
      );
      expect(store.deviceCredential, _deviceCredential);
      expect(store.deleteDeviceCalls, 0);
    },
  );

  test('propagates SESSION_LIMIT_REACHED without retrying', () async {
    final store = _FakeCredentialStore();
    var requests = 0;
    final manager = _manager(
      store,
      MockClient((_) async {
        requests++;
        return _problem(409, 'SESSION_LIMIT_REACHED');
      }),
    );

    await expectLater(
      manager.getSession(),
      throwsA(isA<SessionLimitReachedException>()),
    );
    expect(requests, 1);
    expect(store.deviceCredential, _deviceCredential);
  });

  test(
    'propagates SECURITY_AUTHORITY_5030 and retains Device Credential',
    () async {
      final store = _FakeCredentialStore();
      final manager = _manager(
        store,
        MockClient((_) async => _problem(503, 'SECURITY_AUTHORITY_5030')),
      );

      await expectLater(
        manager.getSession(),
        throwsA(
          isA<SessionApiBackendException>().having(
            (error) => error.code,
            'code',
            'SECURITY_AUTHORITY_5030',
          ),
        ),
      );
      expect(store.deviceCredential, _deviceCredential);
      expect(store.deleteDeviceCalls, 0);
    },
  );

  test('propagates network errors and retains Device Credential', () async {
    final store = _FakeCredentialStore();
    final manager = _manager(
      store,
      MockClient((_) => throw http.ClientException('offline')),
    );

    await expectLater(
      manager.getSession(),
      throwsA(isA<SessionApiNetworkException>()),
    );
    expect(store.deviceCredential, _deviceCredential);
    expect(store.deleteDeviceCalls, 0);
  });

  test('does not report success when Session persistence fails', () async {
    final store = _FakeCredentialStore()..failSessionSave = true;
    final manager = _manager(store, MockClient((_) async => _issuedResponse()));

    await expectLater(manager.getSession(), throwsA(isA<StateError>()));
    expect(store.sessionToken, isNull);
    expect(store.sessionExpiresAt, isNull);
  });

  test('provider constructs manager with an overridable clock', () {
    final container = ProviderContainer(
      overrides: [
        appConfigurationProvider.overrideWithValue(_configuration()),
        credentialStoreProvider.overrideWithValue(_FakeCredentialStore()),
        httpClientFactoryProvider.overrideWithValue(
          () => MockClient((_) async => _issuedResponse()),
        ),
        sessionClockProvider.overrideWithValue(_FixedClock(_now)),
      ],
    );
    addTearDown(container.dispose);

    expect(container.read(sessionManagerProvider), isA<SessionManager>());
  });
}

SessionManager _manager(_FakeCredentialStore store, http.Client client) =>
    SessionManager(
      credentialStore: store,
      sessionApiClient: SessionApiClient(
        configuration: _configuration(),
        client: client,
        credentialStore: store,
      ),
      clock: _FixedClock(_now),
    );

http.Response _issuedResponse() => http.Response(
  jsonEncode({
    'sessionId': 'f92f4552-1e38-4b2c-9a33-47a18eedb310',
    'token': _issuedToken,
    'expiresAt': _futureExpiry.toIso8601String(),
  }),
  200,
  headers: {'content-type': 'application/json'},
);

http.Response _problem(int status, String code) => http.Response(
  jsonEncode({'status': status, 'code': code}),
  status,
  headers: {'content-type': 'application/problem+json'},
);

final class _FixedClock implements SessionClock {
  const _FixedClock(this.value);

  final DateTime value;

  @override
  DateTime now() => value;
}

final class _FakeCredentialStore implements CredentialStore {
  _FakeCredentialStore({
    String? deviceCredential,
    bool withDeviceCredential = true,
    this.sessionToken,
    this.sessionExpiresAt,
  }) : deviceCredential = withDeviceCredential
           ? deviceCredential ?? _deviceCredential
           : null;

  String? deviceCredential;
  String? sessionToken;
  DateTime? sessionExpiresAt;
  bool failSessionSave = false;
  int deleteDeviceCalls = 0;
  int deleteSessionCalls = 0;
  int saveSessionCalls = 0;

  @override
  Future<String?> getDeviceCredential() async => deviceCredential;

  @override
  Future<void> saveDeviceCredential(String credential) async {
    deviceCredential = credential;
  }

  @override
  Future<void> deleteDeviceCredential() async {
    deleteDeviceCalls++;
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
    saveSessionCalls++;
    if (failSessionSave) throw StateError('secure storage failed');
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
