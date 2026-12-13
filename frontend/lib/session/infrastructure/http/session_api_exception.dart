sealed class SessionApiException implements Exception {
  const SessionApiException();
}

final class DeviceCredentialNotFoundException extends SessionApiException {
  const DeviceCredentialNotFoundException();

  @override
  String toString() => 'DeviceCredentialNotFoundException';
}

final class DeviceCredentialRejectedException extends SessionApiException {
  const DeviceCredentialRejectedException();

  @override
  String toString() => 'DeviceCredentialRejectedException';
}

final class SessionLimitReachedException extends SessionApiException {
  const SessionLimitReachedException();

  @override
  String toString() => 'SessionLimitReachedException';
}

final class SessionApiBackendException extends SessionApiException {
  const SessionApiBackendException({
    required this.statusCode,
    required this.code,
    required this.retryable,
    required this.recoveryAction,
  });

  final int statusCode;
  final String? code;
  final bool? retryable;
  final String? recoveryAction;

  @override
  String toString() =>
      'SessionApiBackendException(statusCode: $statusCode, code: $code)';
}

final class SessionApiProtocolException extends SessionApiException {
  const SessionApiProtocolException();

  @override
  String toString() => 'SessionApiProtocolException';
}

final class SessionApiNetworkException extends SessionApiException {
  const SessionApiNetworkException();

  @override
  String toString() => 'SessionApiNetworkException';
}
