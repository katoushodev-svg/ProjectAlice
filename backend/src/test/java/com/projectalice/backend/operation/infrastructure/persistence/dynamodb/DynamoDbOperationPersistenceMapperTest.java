package com.projectalice.backend.operation.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationChange;
import com.projectalice.backend.operation.domain.OperationFailureType;
import com.projectalice.backend.operation.domain.OperationHistory;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.operation.domain.OperationStatus;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class DynamoDbOperationPersistenceMapperTest {
    private static final Instant AT = Instant.parse("2026-10-01T00:00:00.123Z");

    @Test
    void operationAndHistoryRoundTripAllRequiredData() {
        OperationChange created = Operation.create(
                new OperationId("123e4567-e89b-12d3-a456-426614174000"),
                "user-1", "MEMORY_EXPORT", "corr-1", AT);
        Operation pending = created.operation();
        Map<String, AttributeValue> operationItem = DynamoDbOperationMapper.toOperationItem(pending);

        assertEquals("MEMORY_OPERATION#USER#dXNlci0x#123e4567-e89b-12d3-a456-426614174000",
                operationItem.get("pk").s());
        assertEquals("META", operationItem.get("sk").s());
        assertEquals("PENDING", operationItem.get("status").s());
        assertEquals("1", operationItem.get("version").n());
        assertFalse(operationItem.containsKey("failureType"));

        Operation restored = DynamoDbOperationMapper.toDomain(operationItem);
        assertEquals(pending.operationId(), restored.operationId());
        assertEquals(pending.userId(), restored.userId());
        assertEquals(pending.operationType(), restored.operationType());
        assertEquals(pending.correlationId(), restored.correlationId());
        assertEquals(pending.status(), restored.status());
        assertEquals(pending.version(), restored.version());
        assertEquals(pending.createdAt(), restored.createdAt());
        assertEquals(pending.updatedAt(), restored.updatedAt());

        OperationHistory history = created.history();
        Map<String, AttributeValue> historyItem = DynamoDbOperationMapper.toHistoryItem(history, "user-1", pending);
        assertEquals("HISTORY#2026-10-01T00:00:00.123Z#" + history.eventId(),
                historyItem.get("sk").s());
        assertEquals("0", historyItem.get("automaticRetryCount").n());
        assertEquals("0", historyItem.get("manualRetryCount").n());
        assertEquals(history, DynamoDbOperationMapper.toHistoryDomain(historyItem));
    }

    @Test
    void failureAndRetryCountersRoundTripAndVersionAdvances() {
        OperationChange created = Operation.create(
                new OperationId("123e4567-e89b-12d3-a456-426614174000"),
                "user-1", "MEMORY_EXPORT", "corr-1", AT);
        Operation processing = created.operation().beginProcessing(AT.plusSeconds(1)).operation();
        Operation failed = processing.fail(OperationFailureType.PERMANENT, "BAD_INPUT",
                AT.plusSeconds(2), "permanent").operation();

        Map<String, AttributeValue> item = DynamoDbOperationMapper.toOperationItem(failed);
        Operation restored = DynamoDbOperationMapper.toDomain(item);

        assertEquals(OperationStatus.FAILED, restored.status());
        assertEquals(OperationFailureType.PERMANENT, restored.failureType());
        assertEquals(3, restored.version());
        assertEquals("BAD_INPUT", restored.failureCode());
        assertEquals(AT.plusSeconds(2).plus(Operation.TERMINAL_RETENTION), restored.expiresAt());
        assertEquals(failed.operationId(), restored.operationId());
        assertEquals(failed.automaticRetryCount(), restored.automaticRetryCount());
        assertEquals(failed.manualRetryCount(), restored.manualRetryCount());
        assertEquals(failed.terminalAt(), restored.terminalAt());
    }

    @Test
    void keyGenerationUsesEncodedUserUtcAndStableShards() {
        assertEquals("dXNlci0x", DynamoDbOperationKeys.encodedUserId("user-1"));
        assertEquals("2026-10-01T00:00:00.123Z", DynamoDbOperationKeys.utc(AT));

        String operationId = "123e4567-e89b-12d3-a456-426614174000";
        Map<String, AttributeValue> pending = DynamoDbOperationKeys.pendingKey("user-1", operationId, AT);
        assertTrue(pending.get("pk").s().matches("MEMORY_OPERATION#PENDING#SHARD#[0-7]{2}"));
        assertTrue(pending.get("sk").s().startsWith("2026-10-01T00:00:00.123Z#USER#dXNlci0x#OP#"));

        Map<String, AttributeValue> queue = DynamoDbOperationKeys.queueKey(operationId, "event-1", AT);
        assertEquals(pending.get("pk").s().replace("PENDING", "EXECUTION"), queue.get("pk").s());

        assertEquals(DynamoDbOperationKeys.shard(operationId),
                DynamoDbOperationKeys.shard(operationId));
    }

    @Test
    void malformedDomainDataFailsRestoration() {
        OperationChange created = Operation.create(
                new OperationId("123e4567-e89b-12d3-a456-426614174000"),
                "user-1", "MEMORY_EXPORT", "corr-1", AT);
        Map<String, AttributeValue> item = DynamoDbOperationMapper.toOperationItem(created.operation());
        item.remove("operationType");

        assertThrows(IllegalArgumentException.class,
                () -> DynamoDbOperationMapper.toDomain(item));

        Map<String, AttributeValue> badHistory = DynamoDbOperationMapper.toHistoryItem(created.history(), "user-1");
        badHistory.put("toVersion", software.amazon.awssdk.services.dynamodb.model.AttributeValue.builder().n("0").build());
        assertThrows(IllegalArgumentException.class,
                () -> DynamoDbOperationMapper.toHistoryDomain(badHistory));
    }
}
