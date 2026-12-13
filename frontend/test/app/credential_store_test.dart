import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:alice/app/app_providers.dart';
import 'package:alice/app/credential_store.dart';
import 'package:alice/app/flutter_secure_credential_store.dart';

class MemoryFlutterSecureStorage extends FlutterSecureStorage {
  final Map<String, String> values = <String, String>{};
  Object? readFailure;
  Object? writeFailure;
  Object? deleteFailure;

  void _throwIfSet(Object? failure) {
    if (failure != null) throw failure;
  }

  @override
  Future<void> write({
    required String key,
    required String? value,
    AppleOptions? iOptions,
    AndroidOptions? aOptions,
    LinuxOptions? lOptions,
    WebOptions? webOptions,
    AppleOptions? mOptions,
    WindowsOptions? wOptions,
  }) async {
    _throwIfSet(writeFailure);
    if (value == null) {
      values.remove(key);
    } else {
      values[key] = value;
    }
  }

  @override
  Future<String?> read({
    required String key,
    AppleOptions? iOptions,
    AndroidOptions? aOptions,
    LinuxOptions? lOptions,
    WebOptions? webOptions,
    AppleOptions? mOptions,
    WindowsOptions? wOptions,
  }) async {
    _throwIfSet(readFailure);
    return values[key];
  }

  @override
  Future<void> delete({
    required String key,
    AppleOptions? iOptions,
    AndroidOptions? aOptions,
    LinuxOptions? lOptions,
    WebOptions? webOptions,
    AppleOptions? mOptions,
    WindowsOptions? wOptions,
  }) async {
    _throwIfSet(deleteFailure);
    values.remove(key);
  }
}

void main() {
  group('FlutterSecureCredentialStore', () {
    late MemoryFlutterSecureStorage storage;
    late FlutterSecureCredentialStore store;

    setUp(() {
      storage = MemoryFlutterSecureStorage();
      store = FlutterSecureCredentialStore(storage: storage);
    });

    test(
      'saves, reads, and deletes the device credential separately',
      () async {
        const credential = 'device-secret';

        await store.saveDeviceCredential(credential);

        expect(await store.getDeviceCredential(), credential);
        expect(
          storage.values,
          containsPair('alice.device_credential.v1', credential),
        );
        expect(storage.values, isNot(contains('alice.human_session.v1')));

        await store.deleteDeviceCredential();

        expect(await store.getDeviceCredential(), isNull);
      },
    );

    test('saves and reads Session token and expiry as one record', () async {
      const token = 'session-secret';
      final expiresAt = DateTime.utc(2026, 12, 10, 3, 4, 5);

      await store.saveSessionToken(token, expiresAt: expiresAt);

      expect(await store.getSessionToken(), token);
      expect(await store.getSessionExpiresAt(), expiresAt);
      expect(storage.values.keys, contains('alice.human_session.v1'));
    });

    test('updates expiry together with its Session token', () async {
      const token = 'session-secret';
      final expiresAt = DateTime.utc(2026, 12, 11);

      await store.saveSessionExpiresAt(expiresAt, token: token);

      expect(await store.getSessionToken(), token);
      expect(await store.getSessionExpiresAt(), expiresAt);
    });

    test(
      'either Session delete operation removes token and expiry together',
      () async {
        const token = 'session-secret';
        final expiresAt = DateTime.utc(2026, 12, 10);
        await store.saveSessionToken(token, expiresAt: expiresAt);

        await store.deleteSessionToken();

        expect(await store.getSessionToken(), isNull);
        expect(await store.getSessionExpiresAt(), isNull);

        await store.saveSessionToken(token, expiresAt: expiresAt);
        await store.deleteSessionExpiresAt();

        expect(await store.getSessionToken(), isNull);
        expect(await store.getSessionExpiresAt(), isNull);
      },
    );

    test(
      'does not return partial data for a malformed Session record',
      () async {
        storage.values['alice.human_session.v1'] = '{"token":"secret"}';

        await expectLater(store.getSessionToken(), throwsFormatException);
        await expectLater(store.getSessionExpiresAt(), throwsFormatException);
      },
    );

    test(
      'propagates secure-storage write, read, and delete failures',
      () async {
        final expiresAt = DateTime.utc(2026, 12, 10);
        final writeFailure = StateError('write failed');
        storage.writeFailure = writeFailure;
        await expectLater(
          store.saveDeviceCredential('device-secret'),
          throwsA(same(writeFailure)),
        );
        await expectLater(
          store.saveSessionToken('session-secret', expiresAt: expiresAt),
          throwsA(same(writeFailure)),
        );
        await expectLater(
          store.saveSessionExpiresAt(expiresAt, token: 'session-secret'),
          throwsA(same(writeFailure)),
        );

        final readFailure = StateError('read failed');
        storage.readFailure = readFailure;
        await expectLater(
          store.getDeviceCredential(),
          throwsA(same(readFailure)),
        );
        await expectLater(store.getSessionToken(), throwsA(same(readFailure)));
        await expectLater(
          store.getSessionExpiresAt(),
          throwsA(same(readFailure)),
        );

        storage.readFailure = null;
        final deleteFailure = StateError('delete failed');
        storage.deleteFailure = deleteFailure;
        await expectLater(
          store.deleteDeviceCredential(),
          throwsA(same(deleteFailure)),
        );
        await expectLater(
          store.deleteSessionToken(),
          throwsA(same(deleteFailure)),
        );
        await expectLater(
          store.deleteSessionExpiresAt(),
          throwsA(same(deleteFailure)),
        );
      },
    );

    test('credential operations do not write secrets to debug logs', () async {
      final previousDebugPrint = debugPrint;
      final logs = <String>[];
      debugPrint = (String? message, {int? wrapWidth}) {
        if (message != null) logs.add(message);
      };
      try {
        await store.saveDeviceCredential('device-secret');
        await store.getDeviceCredential();
        await store.saveSessionToken(
          'session-secret',
          expiresAt: DateTime.utc(2026, 12, 10),
        );
        await store.getSessionToken();
        await store.deleteDeviceCredential();
        await store.deleteSessionToken();
      } finally {
        debugPrint = previousDebugPrint;
      }

      expect(logs, isEmpty);
      expect(logs.join('\n'), isNot(contains('device-secret')));
      expect(logs.join('\n'), isNot(contains('session-secret')));
    });
  });

  test('credentialStoreProvider exposes the secure implementation', () {
    final container = ProviderContainer();
    addTearDown(container.dispose);

    expect(container.read(credentialStoreProvider), isA<CredentialStore>());
    expect(
      container.read(credentialStoreProvider),
      isA<FlutterSecureCredentialStore>(),
    );
  });
}
