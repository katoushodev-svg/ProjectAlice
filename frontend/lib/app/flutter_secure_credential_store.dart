import 'dart:convert';

import 'package:flutter_secure_storage/flutter_secure_storage.dart';

import 'credential_store.dart';

/// CredentialStore implementation backed by platform secure storage.
///
/// On iOS this uses Keychain. Device credentials and the Session record use
/// separate keys. The Session token and expiry share one serialized value so
/// writes and deletes keep the pair consistent.
final class FlutterSecureCredentialStore implements CredentialStore {
  const FlutterSecureCredentialStore({FlutterSecureStorage? storage})
    : _storage = storage ?? _defaultStorage;

  static const _defaultStorage = FlutterSecureStorage(
    iOptions: IOSOptions(
      accessibility: KeychainAccessibility.unlocked_this_device,
      synchronizable: false,
    ),
  );

  static const _deviceCredentialKey = 'alice.device_credential.v1';
  static const _sessionKey = 'alice.human_session.v1';

  final FlutterSecureStorage _storage;

  @override
  Future<void> saveDeviceCredential(String credential) async {
    if (credential.isEmpty) {
      throw ArgumentError('Device credential must not be empty');
    }
    await _storage.write(key: _deviceCredentialKey, value: credential);
  }

  @override
  Future<String?> getDeviceCredential() =>
      _storage.read(key: _deviceCredentialKey);

  @override
  Future<void> deleteDeviceCredential() =>
      _storage.delete(key: _deviceCredentialKey);

  @override
  Future<void> saveSessionToken(
    String token, {
    required DateTime expiresAt,
  }) async {
    if (token.isEmpty) {
      throw ArgumentError('Session token must not be empty');
    }
    await _writeSession(token, expiresAt);
  }

  @override
  Future<String?> getSessionToken() async => (await _readSession())?.token;

  @override
  Future<void> deleteSessionToken() => _storage.delete(key: _sessionKey);

  @override
  Future<void> saveSessionExpiresAt(
    DateTime expiresAt, {
    required String token,
  }) async {
    if (token.isEmpty) {
      throw ArgumentError('Session token must not be empty');
    }
    await _writeSession(token, expiresAt);
  }

  @override
  Future<DateTime?> getSessionExpiresAt() async =>
      (await _readSession())?.expiresAt;

  @override
  Future<void> deleteSessionExpiresAt() => _storage.delete(key: _sessionKey);

  Future<void> _writeSession(String token, DateTime expiresAt) =>
      _storage.write(
        key: _sessionKey,
        value: jsonEncode(<String, String>{
          'token': token,
          'expiresAt': expiresAt.toUtc().toIso8601String(),
        }),
      );

  Future<_StoredSession?> _readSession() async {
    final encoded = await _storage.read(key: _sessionKey);
    if (encoded == null) return null;

    final Object? decoded;
    try {
      decoded = jsonDecode(encoded);
    } on FormatException {
      throw const FormatException('Stored Session record is invalid');
    }
    if (decoded is! Map<String, dynamic> ||
        decoded['token'] is! String ||
        (decoded['token'] as String).isEmpty ||
        decoded['expiresAt'] is! String) {
      throw const FormatException('Stored Session record is invalid');
    }

    try {
      return _StoredSession(
        decoded['token'] as String,
        DateTime.parse(decoded['expiresAt'] as String).toUtc(),
      );
    } on FormatException {
      throw const FormatException('Stored Session expiry is invalid');
    }
  }
}

final class _StoredSession {
  const _StoredSession(this.token, this.expiresAt);

  final String token;
  final DateTime expiresAt;
}
