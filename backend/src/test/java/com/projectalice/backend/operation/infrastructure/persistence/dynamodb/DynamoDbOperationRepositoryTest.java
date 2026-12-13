package com.projectalice.backend.operation.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationChange;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.audit.domain.AuditEventType;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionCheck;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import com.projectalice.backend.operation.application.idempotency.IdempotencyKeyV4;

class DynamoDbOperationRepositoryTest {
    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");

    @Test
    void sameDigestWithDifferentOperationTypeIsRejected() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        DynamoDbAuditActionFactory auditFactory = mock(DynamoDbAuditActionFactory.class);
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder()
                .item(binding("MEMORY_EXPORT", "same-digest", false, null)).build());
        DynamoDbOperationRepository repository = new DynamoDbOperationRepository(client, "memory", auditFactory);

        assertThrows(OperationRepository.IdempotencyConflictException.class,
                () -> repository.create(create("MEMORY_RESTORE"), "raw-key", "same-digest", lease(), NOW));
        verify(client).getItem(any(GetItemRequest.class));
        verify(client, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void expiredCleanupBindingCanBeReusedForDifferentRequestAndUpdatesOperationType() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        DynamoDbAuditActionFactory auditFactory = mock(DynamoDbAuditActionFactory.class);
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder()
                .item(binding("MEMORY_EXPORT", "old-digest", true, NOW.minusSeconds(1).getEpochSecond())).build());
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());
        when(auditFactory.actions(anyString(), anyString(), anyString(), any(AuditEventType.class), any(Instant.class)))
                .thenReturn(java.util.List.of());
        DynamoDbOperationRepository repository = new DynamoDbOperationRepository(client, "memory", auditFactory);

        var result = repository.create(create("MEMORY_RESTORE"), "raw-key", "new-digest", lease(), NOW);

        assertEquals(false, result.replayed());
        ArgumentCaptor<TransactWriteItemsRequest> request = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(client).transactWriteItems(request.capture());
        var bindingUpdate = request.getValue().transactItems().stream()
                .map(item -> item.update())
                .filter(java.util.Objects::nonNull)
                .findFirst().orElseThrow();
        assertEquals("MEMORY_RESTORE", bindingUpdate.expressionAttributeValues().get(":operationType").s());
        assertEquals("new-digest", bindingUpdate.expressionAttributeValues().get(":digest").s());
        assertTrue(bindingUpdate.updateExpression().contains("#operationType"));
        assertTrue(bindingUpdate.conditionExpression().contains("#expiresAtEpochSeconds <= :now"));
    }

    @Test
    void versionedBindingStoresBinaryKeyHashAndIndependentVersions() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        DynamoDbAuditActionFactory auditFactory = mock(DynamoDbAuditActionFactory.class);
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().build());
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());
        when(auditFactory.actions(anyString(), anyString(), anyString(), any(AuditEventType.class), any(Instant.class)))
                .thenReturn(java.util.List.of());
        var key = IdempotencyKeyV4.parse("550e8400-e29b-41d4-a716-446655440000");
        var repository = new DynamoDbOperationRepository(client, "memory", auditFactory);

        repository.create(create("MEMORY_EXPORT"), key.canonicalValue(), "a".repeat(64),
                new OperationRepository.BindingMetadata(1, 1, "generic-operation-hmac-v1"), lease(), NOW);

        ArgumentCaptor<TransactWriteItemsRequest> request = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(client).transactWriteItems(request.capture());
        var binding = request.getValue().transactItems().stream().map(item -> item.put() == null ? null : item.put().item())
                .filter(java.util.Objects::nonNull).filter(item -> item.containsKey("requestDigest"))
                .findFirst().orElseThrow();
        assertEquals(32, binding.get("keyHash").b().asByteArray().length);
        assertEquals("1", binding.get("requestSchemaVersion").n());
        assertEquals("1", binding.get("digestVersion").n());
        assertEquals("generic-operation-hmac-v1", binding.get("secretVersion").s());
        assertTrue(binding.containsKey("expiresAt"));
    }

    @Test
    void versionedIntakeRejectsLegacyBindingWithoutOverwritingIt() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        DynamoDbAuditActionFactory auditFactory = mock(DynamoDbAuditActionFactory.class);
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder()
                .item(binding("MEMORY_EXPORT", "old-digest", false, null)).build());
        var repository = new DynamoDbOperationRepository(client, "memory", auditFactory);
        var key = IdempotencyKeyV4.parse("550e8400-e29b-41d4-a716-446655440000");

        assertThrows(OperationRepository.LegacyBindingConflictException.class,
                () -> repository.create(create("MEMORY_EXPORT"), key.canonicalValue(), "a".repeat(64),
                        new OperationRepository.BindingMetadata(1, 1, "generic-operation-hmac-v1"), lease(), NOW));
        verify(client, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
    }

    @Test
    void terminalExportChangeIncludesCleanupEnqueueInSameTransaction() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        DynamoDbOperationRepository repository = new DynamoDbOperationRepository(
                client, "memory", mock(DynamoDbAuditActionFactory.class));
        Operation before = create("MEMORY_EXPORT").operation().beginProcessing(NOW.plusSeconds(1)).operation();
        OperationChange terminal = before.succeed(NOW.plusSeconds(2), "EXPORT_DOWNLOAD_COMPLETED");
        var cleanupEnqueue = TransactWriteItem.builder().conditionCheck(ConditionCheck.builder()
                .tableName("export-cleanup").key(Map.of("pk", s("job"), "sk", s("JOB")))
                .conditionExpression("attribute_exists(pk)").build()).build();

        repository.persistChange(before, terminal, lease(), NOW.plusSeconds(2), List.of(cleanupEnqueue));

        ArgumentCaptor<TransactWriteItemsRequest> request = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(client).transactWriteItems(request.capture());
        var actions = request.getValue().transactItems();
        assertEquals(4, actions.size());
        assertEquals("OPERATION", actions.get(1).put().item().get("itemType").s());
        assertEquals("SUCCESS", actions.get(1).put().item().get("status").s());
        assertEquals("OPERATION_HISTORY", actions.get(2).put().item().get("itemType").s());
        assertEquals("export-cleanup", actions.get(3).conditionCheck().tableName());
    }

    private static OperationChange create(String type) {
        return Operation.create(OperationId.generate(), "user-1", type, "correlation-1", NOW);
    }

    private static DistributedLockLease lease() {
        return new DistributedLockLease("user-1", "owner-1", BigInteger.ONE,
                NOW.plusSeconds(60), DistributedLockLease.Priority.NORMAL);
    }

    private static Map<String, AttributeValue> binding(String type, String digest,
                                                        boolean cleanupComplete, Long expiresAt) {
        Map<String, AttributeValue> item = new java.util.HashMap<>();
        item.put("keyHash", s(DynamoDbOperationKeys.keyHash("raw-key")));
        item.put("operationType", s(type));
        item.put("requestDigest", s(digest));
        item.put("cleanupComplete", s(Boolean.toString(cleanupComplete)));
        if (expiresAt != null) item.put("expiresAtEpochSeconds", n(expiresAt));
        return item;
    }

    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
}
