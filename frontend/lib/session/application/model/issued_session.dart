/// Human Session returned once by the Session issuance API.
final class IssuedSession {
  const IssuedSession({
    required this.sessionId,
    required this.token,
    required this.expiresAt,
  });

  final String sessionId;
  final String token;
  final DateTime expiresAt;

  @override
  String toString() =>
      'IssuedSession(sessionId: $sessionId, token: [REDACTED], expiresAt: $expiresAt)';
}
