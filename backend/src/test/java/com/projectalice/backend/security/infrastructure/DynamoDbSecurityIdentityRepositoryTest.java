package com.projectalice.backend.security.infrastructure;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;

class DynamoDbSecurityIdentityRepositoryTest {
    private static final String USER = "d6baf7f1-e333-4428-8f0f-2db0cbba7109";
    private static final DeviceId DEVICE = new DeviceId("49c3ee2c-74ce-4cc8-9ef3-a2b27a4b33d4");
    private static final Instant NOW = Instant.parse("2026-12-06T00:00:00Z");

    @Test
    void sessionIssueStoresDigestAndUsesSingleTransactionWithAuditAndSlot() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class))).thenAnswer(inv -> {
            GetItemRequest request = inv.getArgument(0);
            String sk = request.key().get("sk").s();
            return GetItemResponse.builder().item(Map.of()).build();
        });
        var issued = repository(client).issueSession(USER, DEVICE, new DeviceCredentialVersion(1));
        assertEquals(NOW.plusSeconds(12 * 60 * 60), issued.expiresAt());
        assertEquals(32, java.util.Base64.getUrlDecoder().decode(issued.token()).length);
        assertFalse(issued.toString().contains(issued.token()));
        ArgumentCaptor<TransactWriteItemsRequest> cap = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(client).transactWriteItems(cap.capture());
        var actions = cap.getValue().transactItems();
        assertEquals(7, actions.size());
        assertEquals(1, actions.stream().filter(a -> a.conditionCheck() != null).count());
        var slot = actions.stream().filter(a -> a.put() != null
                && "SESSION_SLOT".equals(a.put().item().get("itemType").s())).findFirst().orElseThrow().put().item();
        assertTrue(slot.get("sk").s().matches("SESSION_SLOT#0[0-4]"));
        var session = actions.stream().filter(a -> a.put() != null
                && "HUMAN_SESSION".equals(a.put().item().get("itemType").s())).findFirst().orElseThrow().put().item();
        assertEquals(32, session.get("tokenHash").b().asByteArray().length);
        assertEquals(DEVICE.value(), session.get("deviceId").s());
        assertEquals("1", session.get("credentialVersion").n());
        assertFalse(session.containsKey("token"));
        var auditOutbox = actions.stream().filter(a -> a.put() != null
                && "AUDIT_OUTBOX".equals(a.put().item().get("itemType").s())).findFirst().orElseThrow().put().item();
        assertEquals("USER", auditOutbox.get("scopeType").s());
        assertTrue(auditOutbox.get("payload").s().contains(issued.sessionId()));
        assertFalse(auditOutbox.get("payload").s().contains(issued.token()));
    }

    @Test
    void fiveLiveSlotsRejectIssuanceWithoutEvictingExistingSession() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class))).thenAnswer(inv -> {
            GetItemRequest request = inv.getArgument(0);
            String sk = request.key().get("sk").s();
            if (sk.startsWith("SESSION_SLOT#")) return GetItemResponse.builder().item(Map.of(
                    "sessionId", AttributeValue.builder().s("existing").build(),
                    "expiresAt", AttributeValue.builder().n(Long.toString(NOW.plusSeconds(60).getEpochSecond())).build())).build();
            return GetItemResponse.builder().item(Map.of()).build();
        });
        assertThrows(DynamoDbSecurityIdentityRepository.SessionLimitReachedException.class,
                () -> repository(client).issueSession(USER, DEVICE, new DeviceCredentialVersion(1)));
        verify(client, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void slotContentionRetriesWithFreshSlotReadAndNewAtomicTransaction() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(Map.of()).build());
        var cancellation = TransactionCanceledException.builder().message("conditional conflict")
                .cancellationReasons(List.of(CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(), CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build(), CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build())).build();
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(cancellation)
                .thenReturn(software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse.builder().build());
        var issued = repository(client).issueSession(USER, DEVICE, new DeviceCredentialVersion(1));
        assertNotNull(issued.token());
        verify(client, times(2)).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void malformedAndWrongLengthSessionTokensAreRejectedWithoutReads() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        assertNull(repository(client).authenticate("not-a-token"));
        assertNull(repository(client).authenticate(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[31])));
        verify(client, never()).getItem(any(GetItemRequest.class));
    }

    @Test
    void validSessionResolvesUserFromStoredTokenLocatorAndChecksAuthoritativeExpiry() throws Exception {
        DynamoDbClient client = mock(DynamoDbClient.class);
        byte[] raw = new byte[32]; java.util.Arrays.fill(raw, (byte) 11);
        String token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        String sessionId = "session-1";
        when(client.getItem(any(GetItemRequest.class))).thenAnswer(inv -> {
            GetItemRequest request = inv.getArgument(0);
            String pk = request.key().get("pk").s();
            String sk = request.key().get("sk").s();
            if (pk.equals("SESSION_TOKEN#" + java.util.HexFormat.of().formatHex(digest)) && sk.equals("LOCATOR"))
                return GetItemResponse.builder().item(Map.of(
                        "userId", AttributeValue.builder().s(USER).build(),
                        "sessionId", AttributeValue.builder().s(sessionId).build())).build();
            if (pk.equals("USER#" + USER) && sk.equals("SESSION#" + sessionId))
                return GetItemResponse.builder().item(Map.of(
                        "status", AttributeValue.builder().s("ACTIVE").build(),
                        "credentialId", AttributeValue.builder().s(DEVICE.value()).build(),
                        "deviceId", AttributeValue.builder().s(DEVICE.value()).build(),
                        "credentialVersion", AttributeValue.builder().n("1").build(),
                        "expiresAt", AttributeValue.builder().n(Long.toString(NOW.plusSeconds(1).getEpochSecond())).build(),
                        "tokenHash", AttributeValue.builder().b(SdkBytes.fromByteArray(digest)).build())).build();
            if (pk.equals("DEVICE_CREDENTIAL#ID#" + DEVICE.value())) return GetItemResponse.builder().item(Map.of(
                    "deviceId", AttributeValue.builder().s(DEVICE.value()).build(),
                    "status", AttributeValue.builder().s("ACTIVE").build(),
                    "credentialVersion", AttributeValue.builder().n("1").build())).build();
            return GetItemResponse.builder().item(Map.of()).build();
        });
        var owner = repository(client).authenticate(token);
        assertNotNull(owner);
        assertEquals(USER, owner.userId());
        assertEquals(sessionId, owner.sessionId());
        assertEquals(DEVICE.value(), owner.credentialId());
        assertEquals(DEVICE.value(), owner.deviceId());
        assertEquals(1, owner.credentialVersion());
    }

    @Test
    void expiredSessionIsRejectedEvenWhenTokenLocatorStillExists() throws Exception {
        DynamoDbClient client = mock(DynamoDbClient.class);
        byte[] raw = new byte[32]; java.util.Arrays.fill(raw, (byte) 15);
        String token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(token.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        when(client.getItem(any(GetItemRequest.class))).thenAnswer(inv -> {
            GetItemRequest request = inv.getArgument(0);
            String pk = request.key().get("pk").s();
            String sk = request.key().get("sk").s();
            if (pk.startsWith("SESSION_TOKEN#")) return GetItemResponse.builder().item(Map.of(
                    "userId", AttributeValue.builder().s(USER).build(),
                    "sessionId", AttributeValue.builder().s("expired-session").build())).build();
            if (pk.equals("USER#" + USER) && sk.equals("SESSION#expired-session")) return GetItemResponse.builder().item(Map.of(
                    "status", AttributeValue.builder().s("ACTIVE").build(),
                    "credentialId", AttributeValue.builder().s("credential-1").build(),
                    "expiresAt", AttributeValue.builder().n(Long.toString(NOW.getEpochSecond())).build(),
                    "tokenHash", AttributeValue.builder().b(SdkBytes.fromByteArray(digest)).build())).build();
            return GetItemResponse.builder().item(Map.of()).build();
        });
        assertNull(repository(client).authenticate(token));
    }

    @Test
    void rotatedOrRevokedOriginatingDeviceInvalidatesOnlyItsSession() throws Exception {
        for (var current : List.of(new DeviceState("ACTIVE", 2), new DeviceState("REVOKED", 1))) {
            byte[] raw = new byte[32]; java.util.Arrays.fill(raw, (byte) 19);
            String token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            DynamoDbClient client = mock(DynamoDbClient.class);
            when(client.getItem(any(GetItemRequest.class))).thenAnswer(inv -> {
                GetItemRequest request = inv.getArgument(0);
                String pk = request.key().get("pk").s();
                String sk = request.key().get("sk").s();
                if (pk.startsWith("SESSION_TOKEN#")) return GetItemResponse.builder().item(Map.of(
                        "userId", AttributeValue.builder().s(USER).build(),
                        "sessionId", AttributeValue.builder().s("bound-session").build())).build();
                if (pk.equals("USER#" + USER) && sk.equals("SESSION#bound-session"))
                    return GetItemResponse.builder().item(Map.of(
                            "status", AttributeValue.builder().s("ACTIVE").build(),
                            "credentialId", AttributeValue.builder().s(DEVICE.value()).build(),
                            "deviceId", AttributeValue.builder().s(DEVICE.value()).build(),
                            "credentialVersion", AttributeValue.builder().n("1").build(),
                            "expiresAt", AttributeValue.builder().n(Long.toString(NOW.plusSeconds(300).getEpochSecond())).build(),
                            "tokenHash", AttributeValue.builder().b(SdkBytes.fromByteArray(digest)).build())).build();
                if (pk.equals("DEVICE_CREDENTIAL#ID#" + DEVICE.value())) return GetItemResponse.builder().item(Map.of(
                        "deviceId", AttributeValue.builder().s(DEVICE.value()).build(),
                        "status", AttributeValue.builder().s(current.status()).build(),
                        "credentialVersion", AttributeValue.builder().n(Long.toString(current.version())).build())).build();
                return GetItemResponse.builder().item(Map.of()).build();
            });
            assertNull(repository(client).authenticate(token));
        }
    }

    private static DynamoDbSecurityIdentityRepository repository(DynamoDbClient client) {
        return new DynamoDbSecurityIdentityRepository(client, "security", "memory", new DynamoDbAuditActionFactory(client,
                new AuditTableNames("events", "coordination")), Clock.fixed(NOW, ZoneOffset.UTC));
    }
    private record DeviceState(String status, int version) {}
}
