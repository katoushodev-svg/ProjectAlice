/// Clock abstraction used for Session expiry decisions.
abstract interface class SessionClock {
  DateTime now();
}

final class SystemSessionClock implements SessionClock {
  const SystemSessionClock();

  @override
  DateTime now() => DateTime.now().toUtc();
}
