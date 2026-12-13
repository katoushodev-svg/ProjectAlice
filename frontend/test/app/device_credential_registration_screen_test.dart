import 'dart:async';

import 'package:alice/app/app_providers.dart';
import 'package:alice/app/credential_store.dart';
import 'package:alice/app/device_credential_registration_screen.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets('credential is masked by default and can be revealed', (
    WidgetTester tester,
  ) async {
    await tester.pumpWidget(_testApp(_FakeCredentialStore()));

    expect(
      tester.widget<EditableText>(find.byType(EditableText)).obscureText,
      isTrue,
    );

    await tester.tap(find.byTooltip('Credentialを表示'));
    await tester.pump();

    expect(
      tester.widget<EditableText>(find.byType(EditableText)).obscureText,
      isFalse,
    );
  });

  testWidgets('saves credential and clears the input on success', (
    WidgetTester tester,
  ) async {
    final store = _FakeCredentialStore();
    await tester.pumpWidget(_testApp(store));
    await tester.enterText(find.byType(TextFormField), 'private-credential');
    await tester.tap(find.text('安全に保存'));
    await tester.pumpAndSettle();

    expect(store.savedDeviceCredential, 'private-credential');
    expect(find.text('private-credential'), findsNothing);
    expect(find.text('端末Credentialを安全に保存しました。'), findsOneWidget);
  });

  testWidgets('shows a safe error and prevents duplicate submissions', (
    WidgetTester tester,
  ) async {
    final store = _FakeCredentialStore()..saveCompleter = Completer<void>();
    await tester.pumpWidget(_testApp(store));
    await tester.enterText(find.byType(TextFormField), 'secret-value');
    await tester.tap(find.text('安全に保存'));
    await tester.pump();
    await tester.tap(find.byType(FilledButton));
    await tester.pump();

    expect(store.saveCalls, 1);
    store.saveCompleter!.completeError(
      StateError('secret-value storage detail'),
    );
    await tester.pumpAndSettle();

    final status = tester.widget<Text>(
      find.byKey(const ValueKey('credential-registration-status')),
    );
    expect(status.data, '端末Credentialを保存できませんでした。もう一度お試しください。');
    expect(status.data, isNot(contains('secret-value')));
    expect(find.byType(DeviceCredentialRegistrationScreen), findsOneWidget);
  });
}

Widget _testApp(_FakeCredentialStore store) => ProviderScope(
  overrides: [credentialStoreProvider.overrideWithValue(store)],
  child: const MaterialApp(home: DeviceCredentialRegistrationScreen()),
);

final class _FakeCredentialStore implements CredentialStore {
  String? savedDeviceCredential;
  Completer<void>? saveCompleter;
  int saveCalls = 0;

  @override
  Future<void> saveDeviceCredential(String credential) {
    saveCalls++;
    savedDeviceCredential = credential;
    return saveCompleter?.future ?? Future<void>.value();
  }

  @override
  Future<String?> getDeviceCredential() async => savedDeviceCredential;

  @override
  Future<void> deleteDeviceCredential() async {
    savedDeviceCredential = null;
  }

  @override
  Future<String?> getSessionToken() async => null;

  @override
  Future<DateTime?> getSessionExpiresAt() async => null;

  @override
  Future<void> saveSessionToken(
    String token, {
    required DateTime expiresAt,
  }) async {}

  @override
  Future<void> saveSessionExpiresAt(
    DateTime expiresAt, {
    required String token,
  }) async {}

  @override
  Future<void> deleteSessionToken() async {}

  @override
  Future<void> deleteSessionExpiresAt() async {}
}
