/// Secure persistence for device credentials and human sessions.
///
/// Session token and expiry are stored as one record so they cannot be updated
/// or removed independently in the underlying secure store.
abstract interface class CredentialStore {
  Future<void> saveDeviceCredential(String credential);

  Future<String?> getDeviceCredential();

  Future<void> deleteDeviceCredential();

  Future<void> saveSessionToken(String token, {required DateTime expiresAt});

  Future<String?> getSessionToken();

  /// Deletes the complete Session record, including its expiry.
  Future<void> deleteSessionToken();

  Future<void> saveSessionExpiresAt(
    DateTime expiresAt, {
    required String token,
  });

  Future<DateTime?> getSessionExpiresAt();

  /// Deletes the complete Session record, including its token.
  Future<void> deleteSessionExpiresAt();
}
