import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../session/application/session_manager.dart';
import 'app_providers.dart';

enum AuthenticationStatus {
  initializing,
  deviceCredentialRequired,
  authenticating,
  authenticated,
  credentialInvalid,
  sessionLimitReached,
  serviceUnavailable,
}

class AuthenticationState {
  const AuthenticationState(this.status);

  final AuthenticationStatus status;
}

/// Resolves application authentication before the Conversation UI is created.
class AuthenticationController extends Notifier<AuthenticationState> {
  Future<void>? _inFlight;

  @override
  AuthenticationState build() =>
      const AuthenticationState(AuthenticationStatus.initializing);

  /// Checks the stored credential and obtains a valid Session once at startup.
  Future<void> initialize() => _authenticate();

  /// Starts authentication after the registration screen successfully saves.
  Future<void> deviceCredentialRegistered() => _authenticate();

  /// Explicit retry for a user-visible network or backend failure.
  Future<void> retry() => _authenticate();

  Future<void> _authenticate() {
    final active = _inFlight;
    if (active != null) return active;

    late final Future<void> operation;
    operation = _runAuthentication().whenComplete(() {
      if (identical(_inFlight, operation)) _inFlight = null;
    });
    _inFlight = operation;
    return operation;
  }

  Future<void> _runAuthentication() async {
    state = const AuthenticationState(AuthenticationStatus.initializing);
    try {
      final credential = await ref
          .read(credentialStoreProvider)
          .getDeviceCredential();
      if (credential == null || credential.isEmpty) {
        state = const AuthenticationState(
          AuthenticationStatus.deviceCredentialRequired,
        );
        return;
      }

      state = const AuthenticationState(AuthenticationStatus.authenticating);
      await ref.read(sessionManagerProvider).getSession();
      state = const AuthenticationState(AuthenticationStatus.authenticated);
    } on DeviceCredentialNotFoundException {
      state = const AuthenticationState(
        AuthenticationStatus.deviceCredentialRequired,
      );
    } on DeviceCredentialRejectedException {
      state = const AuthenticationState(AuthenticationStatus.credentialInvalid);
    } on SessionLimitReachedException {
      state = const AuthenticationState(
        AuthenticationStatus.sessionLimitReached,
      );
    } on SessionApiNetworkException {
      state = const AuthenticationState(
        AuthenticationStatus.serviceUnavailable,
      );
    } on SessionApiBackendException {
      state = const AuthenticationState(
        AuthenticationStatus.serviceUnavailable,
      );
    } on SessionApiProtocolException {
      state = const AuthenticationState(
        AuthenticationStatus.serviceUnavailable,
      );
    } on SessionManagerInvalidSessionException {
      state = const AuthenticationState(
        AuthenticationStatus.serviceUnavailable,
      );
    } catch (_) {
      // Keep implementation details and any credential data out of the UI.
      state = const AuthenticationState(
        AuthenticationStatus.serviceUnavailable,
      );
    }
  }
}
