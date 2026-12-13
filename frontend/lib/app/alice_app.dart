import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../conversation/presentation/screen/conversation_screen.dart';
import 'app_providers.dart';
import 'authentication_controller.dart';
import 'device_credential_registration_screen.dart';
import 'theme/alice_theme.dart';

class AliceApp extends StatelessWidget {
  const AliceApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      debugShowCheckedModeBanner: false,
      title: 'Alice',
      theme: AliceTheme.darkTheme,
      darkTheme: AliceTheme.darkTheme,
      themeMode: ThemeMode.dark,
      home: const _AuthenticationGate(),
      routes: {
        DeviceCredentialRegistrationScreen.routeName: (context) => Consumer(
          builder: (context, ref, _) => DeviceCredentialRegistrationScreen(
            onRegistered: () {
              ref
                  .read(authenticationControllerProvider.notifier)
                  .deviceCredentialRegistered();
              Navigator.of(context).pop();
            },
          ),
        ),
      },
    );
  }
}

class _AuthenticationGate extends ConsumerStatefulWidget {
  const _AuthenticationGate();

  @override
  ConsumerState<_AuthenticationGate> createState() =>
      _AuthenticationGateState();
}

class _AuthenticationGateState extends ConsumerState<_AuthenticationGate> {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) {
        ref.read(authenticationControllerProvider.notifier).initialize();
      }
    });
  }

  @override
  Widget build(BuildContext context) {
    final state = ref.watch(authenticationControllerProvider);
    switch (state.status) {
      case AuthenticationStatus.initializing:
      case AuthenticationStatus.authenticating:
        return const Scaffold(body: Center(child: CircularProgressIndicator()));
      case AuthenticationStatus.deviceCredentialRequired:
      case AuthenticationStatus.credentialInvalid:
        return DeviceCredentialRegistrationScreen(
          onRegistered: () => ref
              .read(authenticationControllerProvider.notifier)
              .deviceCredentialRegistered(),
        );
      case AuthenticationStatus.authenticated:
        return const ConversationScreen();
      case AuthenticationStatus.sessionLimitReached:
        return const _AuthenticationErrorScreen(
          message: 'Session発行上限に達しました。管理者にお問い合わせください。',
        );
      case AuthenticationStatus.serviceUnavailable:
        return _AuthenticationErrorScreen(
          message: '認証サービスに接続できませんでした。通信状態を確認して再試行してください。',
          onRetry: () =>
              ref.read(authenticationControllerProvider.notifier).retry(),
        );
    }
  }
}

class _AuthenticationErrorScreen extends StatelessWidget {
  const _AuthenticationErrorScreen({required this.message, this.onRetry});

  final String message;
  final VoidCallback? onRetry;

  @override
  Widget build(BuildContext context) => Scaffold(
    body: Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(message, textAlign: TextAlign.center),
            if (onRetry != null) ...[
              const SizedBox(height: 16),
              FilledButton(onPressed: onRetry, child: const Text('再試行')),
            ],
          ],
        ),
      ),
    ),
  );
}
