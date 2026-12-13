import 'dart:convert';

import 'package:alice/app/alice_app.dart';
import 'package:alice/app/app_configuration.dart';
import 'package:alice/app/app_providers.dart';
import 'package:alice/app/credential_store.dart';
import 'package:alice/app/device_credential_registration_screen.dart';
import 'package:alice/conversation/application/model/conversation_send_event.dart';
import 'package:alice/conversation/application/model/message_page.dart';
import 'package:alice/conversation/application/port/conversation_gateway.dart';
import 'package:alice/conversation/domain/conversation.dart';
import 'package:alice/conversation/domain/outgoing_message.dart';
import 'package:alice/conversation/presentation/provider/conversation_providers.dart';
import 'package:alice/conversation/presentation/screen/conversation_screen.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';

const _credential = 'device-credential';
const _token = 'sssssssssssssssssssssssssssssssssssssssssss';
final _expiry = DateTime.now().toUtc().add(const Duration(hours: 1));

void main() {
  testWidgets('missing credential shows registration before Conversation', (
    WidgetTester tester,
  ) async {
    final store = _FakeCredentialStore();
    final gateway = _FakeGateway();
    await tester.pumpWidget(_app(store, gateway));
    await tester.pump();
    await tester.pump();

    expect(find.byType(DeviceCredentialRegistrationScreen), findsOneWidget);
    expect(find.byType(ConversationScreen), findsNothing);
    expect(gateway.getConversationCalls, 0);
  });

  testWidgets('registration authenticates before loading Conversation', (
    WidgetTester tester,
  ) async {
    final store = _FakeCredentialStore();
    final gateway = _FakeGateway();
    var sessionRequests = 0;
    await tester.pumpWidget(
      _app(
        store,
        gateway,
        client: MockClient((request) async {
          sessionRequests++;
          expect(request.url.path, '/api/v1/security/sessions');
          expect(request.headers['authorization'], 'Bearer $_credential');
          return http.Response(
            jsonEncode({
              'sessionId': 'session-1',
              'token': _token,
              'expiresAt': _expiry.toIso8601String(),
            }),
            200,
            headers: {'content-type': 'application/json'},
          );
        }),
      ),
    );
    await tester.pump();
    await tester.pump();

    expect(gateway.getConversationCalls, 0);
    await tester.enterText(find.byType(TextFormField), _credential);
    await tester.tap(find.text('安全に保存'));
    await tester.pump();
    await tester.pump();
    await tester.pump();

    expect(sessionRequests, 1);
    expect(store.savedDeviceCredential, _credential);
    expect(find.byType(ConversationScreen), findsOneWidget);
    expect(gateway.getConversationCalls, 1);
  });

  testWidgets('reuses a valid stored Session without requesting a new one', (
    WidgetTester tester,
  ) async {
    final store = _FakeCredentialStore()
      ..savedDeviceCredential = _credential
      ..sessionToken = _token
      ..sessionExpiresAt = _expiry;
    final gateway = _FakeGateway();
    await tester.pumpWidget(
      _app(
        store,
        gateway,
        client: MockClient((_) async => fail('Session should be reused')),
      ),
    );
    await tester.pump();
    await tester.pump();
    await tester.pump();

    expect(find.byType(ConversationScreen), findsOneWidget);
    expect(gateway.getConversationCalls, 1);
  });

  testWidgets('rejected credential returns to registration', (
    WidgetTester tester,
  ) async {
    final store = _FakeCredentialStore()..savedDeviceCredential = _credential;
    await tester.pumpWidget(
      _app(
        store,
        _FakeGateway(),
        client: MockClient(
          (_) async => http.Response(
            jsonEncode({'code': 'DEVICE_AUTHENTICATION_REQUIRED'}),
            401,
            headers: {'content-type': 'application/json'},
          ),
        ),
      ),
    );
    await tester.pump();
    await tester.pump();

    expect(find.byType(DeviceCredentialRegistrationScreen), findsOneWidget);
    expect(store.savedDeviceCredential, _credential);
  });

  testWidgets('session limit shows administrator guidance without retry', (
    WidgetTester tester,
  ) async {
    final store = _FakeCredentialStore()..savedDeviceCredential = _credential;
    await tester.pumpWidget(
      _app(
        store,
        _FakeGateway(),
        client: MockClient(
          (_) async => http.Response(
            jsonEncode({'code': 'SESSION_LIMIT_REACHED'}),
            409,
            headers: {'content-type': 'application/json'},
          ),
        ),
      ),
    );
    await tester.pump();
    await tester.pump();

    expect(find.text('Session発行上限に達しました。管理者にお問い合わせください。'), findsOneWidget);
    expect(find.text('再試行'), findsNothing);
    expect(store.savedDeviceCredential, _credential);
  });

  testWidgets('network failure preserves credential and retries only on tap', (
    WidgetTester tester,
  ) async {
    final store = _FakeCredentialStore()..savedDeviceCredential = _credential;
    var requests = 0;
    await tester.pumpWidget(
      _app(
        store,
        _FakeGateway(),
        client: MockClient((_) async {
          requests++;
          throw http.ClientException('offline');
        }),
      ),
    );
    await tester.pump();
    await tester.pump();

    expect(find.text('認証サービスに接続できませんでした。通信状態を確認して再試行してください。'), findsOneWidget);
    expect(requests, 1);
    expect(store.savedDeviceCredential, _credential);

    await tester.tap(find.text('再試行'));
    await tester.pump();
    await tester.pump();
    expect(requests, 2);
    expect(store.savedDeviceCredential, _credential);
  });

  testWidgets('AliceApp exposes the device credential registration route', (
    WidgetTester tester,
  ) async {
    await tester.pumpWidget(_app(_FakeCredentialStore(), _FakeGateway()));
    await tester.pump();
    tester
        .state<NavigatorState>(find.byType(Navigator))
        .pushNamed(DeviceCredentialRegistrationScreen.routeName);
    await tester.pumpAndSettle();

    expect(find.byType(DeviceCredentialRegistrationScreen), findsOneWidget);
  });
}

Widget _app(
  _FakeCredentialStore store,
  _FakeGateway gateway, {
  http.Client? client,
}) => ProviderScope(
  overrides: [
    credentialStoreProvider.overrideWithValue(store),
    appConfigurationProvider.overrideWithValue(
      AppConfiguration.fromRaw(
        rawBaseUrl: 'http://127.0.0.1:8080',
        allowLocalHttp: true,
      ),
    ),
    if (client != null)
      httpClientFactoryProvider.overrideWithValue(() => client),
    conversationGatewayProvider.overrideWithValue(gateway),
  ],
  child: const AliceApp(),
);

final class _FakeCredentialStore implements CredentialStore {
  String? savedDeviceCredential;
  String? sessionToken;
  DateTime? sessionExpiresAt;

  @override
  Future<void> saveDeviceCredential(String credential) async {
    savedDeviceCredential = credential;
  }

  @override
  Future<String?> getDeviceCredential() async => savedDeviceCredential;

  @override
  Future<void> deleteDeviceCredential() async {
    savedDeviceCredential = null;
  }

  @override
  Future<void> saveSessionToken(
    String token, {
    required DateTime expiresAt,
  }) async {
    sessionToken = token;
    sessionExpiresAt = expiresAt;
  }

  @override
  Future<String?> getSessionToken() async => sessionToken;

  @override
  Future<void> deleteSessionToken() async {
    sessionToken = null;
    sessionExpiresAt = null;
  }

  @override
  Future<void> saveSessionExpiresAt(
    DateTime expiresAt, {
    required String token,
  }) async {
    sessionToken = token;
    sessionExpiresAt = expiresAt;
  }

  @override
  Future<DateTime?> getSessionExpiresAt() async => sessionExpiresAt;

  @override
  Future<void> deleteSessionExpiresAt() async {
    sessionToken = null;
    sessionExpiresAt = null;
  }
}

final class _FakeGateway implements ConversationGateway {
  int getConversationCalls = 0;

  @override
  Future<GatewayResult<Conversation?>> getConversation() async {
    getConversationCalls++;
    return const GatewaySuccess(null);
  }

  @override
  Future<GatewayResult<MessagePage>> getMessages({
    int limit = 50,
    String? cursor,
  }) async => GatewaySuccess(
    MessagePage(messages: const [], nextCursor: null, hasMore: false),
  );

  @override
  Stream<ConversationSendEvent> sendMessage(OutgoingMessage outgoingMessage) =>
      const Stream.empty();
}
