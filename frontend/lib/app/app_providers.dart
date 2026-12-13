import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:http/http.dart' as http;

import '../session/application/session_clock.dart';
import '../session/application/session_manager.dart';
import 'authentication_controller.dart';
import '../session/infrastructure/http/authenticated_http_client.dart';
import '../session/infrastructure/http/session_api_client.dart';
import 'app_configuration.dart';
import 'credential_store.dart';
import 'flutter_secure_credential_store.dart';

/// Type alias for a function that creates HTTP clients.
typedef HttpClientFactory = http.Client Function();

/// Provider for the application configuration.
///
/// Must be overridden with a valid [AppConfiguration] before use.
/// Throws [UnimplementedError] if accessed without being overridden.
final appConfigurationProvider = Provider<AppConfiguration>((ref) {
  throw UnimplementedError(
    'appConfigurationProvider must be overridden with a valid AppConfiguration',
  );
});

/// Provider for the HTTP client factory function.
///
/// Returns a function that creates [http.Client] instances.
/// Can be overridden in tests to provide a tracking factory.
final httpClientFactoryProvider = Provider<HttpClientFactory>((ref) {
  return http.Client.new;
});

/// Provider for a shared HTTP client instance.
///
/// Creates a single [http.Client] instance per [ProviderContainer].
/// The client is automatically closed when the container is disposed.
///
/// This is a Factory provider that ensures:
/// - Exactly one client instance per container
/// - Automatic resource cleanup via `ref.onDispose`
/// - Injectable factory for testing
final httpClientProvider = Provider<http.Client>((ref) {
  final factory = ref.watch(httpClientFactoryProvider);
  final client = factory();

  ref.onDispose(() {
    client.close();
  });

  return client;
});

/// Credential store shared by authentication-related application services.
final credentialStoreProvider = Provider<CredentialStore>((ref) {
  return const FlutterSecureCredentialStore();
});

/// Client for requesting a Human Session with a stored Device Credential.
final sessionApiClientProvider = Provider<SessionApiClient>((ref) {
  return SessionApiClient(
    configuration: ref.watch(appConfigurationProvider),
    client: ref.watch(httpClientProvider),
    credentialStore: ref.watch(credentialStoreProvider),
  );
});

/// Clock used by SessionManager; tests can override it deterministically.
final sessionClockProvider = Provider<SessionClock>((ref) {
  return const SystemSessionClock();
});

/// Coordinates valid Session reuse, refresh, and secure persistence.
final sessionManagerProvider = Provider<SessionManager>((ref) {
  return SessionManager(
    credentialStore: ref.watch(credentialStoreProvider),
    sessionApiClient: ref.watch(sessionApiClientProvider),
    clock: ref.watch(sessionClockProvider),
  );
});

/// Application-wide authentication state and startup coordinator.
final authenticationControllerProvider =
    NotifierProvider<AuthenticationController, AuthenticationState>(
      AuthenticationController.new,
    );

/// HTTP client that adds Human Session authentication to protected routes.
final authenticatedHttpClientProvider = Provider<http.Client>((ref) {
  return AuthenticatedHttpClient(
    innerClient: ref.watch(httpClientProvider),
    sessionManager: ref.watch(sessionManagerProvider),
  );
});
