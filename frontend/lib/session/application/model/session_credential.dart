/// A stored Human Session credential that is still valid for authentication.
final class SessionCredential {
  const SessionCredential({required this.token, required this.expiresAt});

  final String token;
  final DateTime expiresAt;

  @override
  String toString() =>
      'SessionCredential(token: [REDACTED], expiresAt: $expiresAt)';
}
