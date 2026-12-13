import 'dart:async';

import '../../app/credential_store.dart';
import '../infrastructure/http/session_api_client.dart';
import 'model/session_credential.dart';
import 'session_clock.dart';

export '../infrastructure/http/session_api_exception.dart';

/// Reuses a valid stored Session or issues and securely persists a new one.
final class SessionManager {
  SessionManager({
    required CredentialStore credentialStore,
    required SessionApiClient sessionApiClient,
    required SessionClock clock,
  }) : this._(credentialStore, sessionApiClient, clock);

  SessionManager._(this._credentialStore, this._sessionApiClient, this._clock);

  final CredentialStore _credentialStore;
  final SessionApiClient _sessionApiClient;
  final SessionClock _clock;

  Future<SessionCredential>? _inFlight;
  Future<void> _operationQueue = Future<void>.value();

  /// Returns a valid Session, sharing concurrent refresh work as one request.
  Future<SessionCredential> getSession() {
    final current = _inFlight;
    if (current != null) return current;

    late final Future<SessionCredential> request;
    request = _runExclusive(_loadOrIssueSession).whenComplete(() {
      if (identical(_inFlight, request)) _inFlight = null;
    });
    _inFlight = request;
    return request;
  }

  /// Invalidates [session] only if it is still the stored Session.
  ///
  /// Reads, deletes, and refreshes are serialized so a late 401 for an older
  /// Session cannot remove a newer Session written by another request.
  Future<void> invalidateSession(SessionCredential session) =>
      _runExclusive(() async {
        final currentToken = await _credentialStore.getSessionToken();
        if (currentToken == session.token) {
          await _credentialStore.deleteSessionToken();
        }
      });

  Future<T> _runExclusive<T>(Future<T> Function() action) {
    final result = _operationQueue.then((_) => action());
    _operationQueue = result.then<void>(
      (_) {},
      onError: (Object error, StackTrace stackTrace) {},
    );
    return result;
  }

  Future<SessionCredential> _loadOrIssueSession() async {
    final token = await _credentialStore.getSessionToken();
    final expiresAt = await _credentialStore.getSessionExpiresAt();
    if (token != null &&
        token.isNotEmpty &&
        expiresAt != null &&
        expiresAt.isAfter(_clock.now())) {
      return SessionCredential(token: token, expiresAt: expiresAt);
    }

    // Remove a stale or incomplete pair before attempting a replacement.
    // CredentialStore deletes the token and expiry as one stored record.
    if (token != null || expiresAt != null) {
      await _credentialStore.deleteSessionToken();
    }

    final issued = await _sessionApiClient.issueSession();
    if (!issued.expiresAt.isAfter(_clock.now())) {
      throw const SessionManagerInvalidSessionException();
    }

    await _credentialStore.saveSessionToken(
      issued.token,
      expiresAt: issued.expiresAt,
    );
    return SessionCredential(token: issued.token, expiresAt: issued.expiresAt);
  }
}

/// The Backend returned a Session that had already expired by receipt.
final class SessionManagerInvalidSessionException implements Exception {
  const SessionManagerInvalidSessionException();

  @override
  String toString() => 'SessionManagerInvalidSessionException';
}
