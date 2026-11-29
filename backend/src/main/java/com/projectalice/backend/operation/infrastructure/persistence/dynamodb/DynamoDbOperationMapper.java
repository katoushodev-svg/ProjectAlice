package com.projectalice.backend.operation.infrastructure.persistence.dynamodb;

import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationFailureType;
import com.projectalice.backend.operation.domain.OperationHistory;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.operation.domain.OperationStatus;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

final class DynamoDbOperationMapper {
    private DynamoDbOperationMapper() {}

    static Map<String, AttributeValue> toOperationItem(Operation operation) {
        Map<String, AttributeValue> item = new HashMap<>(
                DynamoDbOperationKeys.operationKey(operation.userId(), operation.operationId().value()));
        item.put("itemType", s("OPERATION"));
        item.put("schemaVersion", n(1));
        item.put("operationId", s(operation.operationId().value()));
        item.put("userId", s(operation.userId()));
        item.put("operationType", s(operation.operationType()));
        item.put("correlationId", s(operation.correlationId()));
        item.put("status", s(operation.status().name()));
        if (operation.failureType() != null) item.put("failureType", s(operation.failureType().name()));
        item.put("version", n(operation.version()));
        item.put("createdAt", s(operation.createdAt().toString()));
        item.put("updatedAt", s(operation.updatedAt().toString()));
        if (operation.startedAt() != null) item.put("startedAt", s(operation.startedAt().toString()));
        if (operation.terminalAt() != null) item.put("terminalAt", s(operation.terminalAt().toString()));
        item.put("automaticRetryCount", n(operation.automaticRetryCount()));
        item.put("manualRetryCount", n(operation.manualRetryCount()));
        if (operation.lastRetryAt() != null) item.put("lastRetryAt", s(operation.lastRetryAt().toString()));
        if (operation.failureCode() != null) item.put("failureCode", s(operation.failureCode()));
        if (operation.failureOccurredAt() != null) item.put("failureOccurredAt", s(operation.failureOccurredAt().toString()));
        item.put("cancellationRequested", b(operation.cancellationRequested()));
        if (operation.cancellationRequestedAt() != null) item.put("cancellationRequestedAt", s(operation.cancellationRequestedAt().toString()));
        if (operation.cancellationRequestedBy() != null) item.put("cancellationRequestedBy", s(operation.cancellationRequestedBy()));
        if (operation.expiresAt() != null) item.put("expiresAt", s(operation.expiresAt().toString()));
        return item;
    }

    static Operation toDomain(Map<String, AttributeValue> item) {
        return Operation.reconstitute(
                new OperationId(requiredString(item, "operationId")),
                requiredString(item, "userId"), requiredString(item, "operationType"),
                requiredString(item, "correlationId"),
                OperationStatus.valueOf(requiredString(item, "status")),
                optionalString(item, "failureType") == null ? null : OperationFailureType.valueOf(optionalString(item, "failureType")),
                requiredLong(item, "version"), Instant.parse(requiredString(item, "createdAt")),
                Instant.parse(requiredString(item, "updatedAt")),
                optionalInstant(item, "startedAt"), optionalInstant(item, "terminalAt"),
                (int) requiredLong(item, "automaticRetryCount"), (int) requiredLong(item, "manualRetryCount"),
                optionalInstant(item, "lastRetryAt"), optionalString(item, "failureCode"),
                optionalInstant(item, "failureOccurredAt"), optionalBoolean(item, "cancellationRequested"),
                optionalInstant(item, "cancellationRequestedAt"), optionalString(item, "cancellationRequestedBy"),
                optionalInstant(item, "expiresAt"));
    }

    static Map<String, AttributeValue> toHistoryItem(OperationHistory history, String userId) {
        return toHistoryItem(history, userId, null);
    }

    static Map<String, AttributeValue> toHistoryItem(OperationHistory history, String userId, Operation operation) {
        Map<String, AttributeValue> item = new HashMap<>(
                DynamoDbOperationKeys.historyKey(userId, history.operationId().value(), history.occurredAt(), history.eventId()));
        item.put("itemType", s("OPERATION_HISTORY"));
        item.put("schemaVersion", n(1));
        item.put("eventId", s(history.eventId()));
        item.put("operationId", s(history.operationId().value()));
        if (history.fromStatus() != null) item.put("fromStatus", s(history.fromStatus().name()));
        item.put("toStatus", s(history.toStatus().name()));
        item.put("fromVersion", n(history.fromVersion()));
        item.put("toVersion", n(history.toVersion()));
        item.put("operationVersion", n(history.toVersion()));
        item.put("eventType", s(history.eventType().name()));
        item.put("timestamp", s(history.occurredAt().toString()));
        item.put("occurredAt", s(history.occurredAt().toString()));
        if (history.reasonCode() != null) item.put("reasonCode", s(history.reasonCode()));
        if (history.failureType() != null) item.put("failureType", s(history.failureType().name()));
        if (history.failureCode() != null) item.put("failureCode", s(history.failureCode()));
        item.put("correlationId", s(history.correlationId()));
        if (history.recoveryId() != null) item.put("recoveryId", s(history.recoveryId()));
        item.put("actorType", s("SYSTEM"));
        item.put("actorId", s(userId));
        item.put("automaticRetryCount", n(operation == null ? 0 : operation.automaticRetryCount()));
        item.put("manualRetryCount", n(operation == null ? 0 : operation.manualRetryCount()));
        return item;
    }

    static OperationHistory toHistoryDomain(Map<String, AttributeValue> item) {
        OperationStatus fromStatus = optionalString(item, "fromStatus") == null
                ? null : OperationStatus.valueOf(optionalString(item, "fromStatus"));
        OperationFailureType failureType = optionalString(item, "failureType") == null
                ? null : OperationFailureType.valueOf(optionalString(item, "failureType"));
        return new OperationHistory(
                requiredString(item, "eventId"),
                new OperationId(requiredString(item, "operationId")),
                fromStatus,
                OperationStatus.valueOf(requiredString(item, "toStatus")),
                requiredLong(item, "fromVersion"),
                requiredLong(item, "toVersion"),
                com.projectalice.backend.operation.domain.OperationHistory.EventType.valueOf(requiredString(item, "eventType")),
                Instant.parse(requiredString(item, "occurredAt")),
                optionalString(item, "reasonCode"),
                failureType,
                optionalString(item, "failureCode"),
                requiredString(item, "correlationId"),
                optionalString(item, "recoveryId"));
    }

    private static String requiredString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.s() == null) throw new IllegalArgumentException("Missing operation attribute: " + name);
        return value.s();
    }
    private static String optionalString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        return value == null ? null : value.s();
    }
    private static long requiredLong(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.n() == null) throw new IllegalArgumentException("Missing operation attribute: " + name);
        return Long.parseLong(value.n());
    }
    private static Instant optionalInstant(Map<String, AttributeValue> item, String name) {
        String value = optionalString(item, name);
        return value == null ? null : Instant.parse(value);
    }
    private static boolean optionalBoolean(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        return value != null && value.bool() != null && value.bool();
    }
    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
    private static AttributeValue b(boolean value) { return AttributeValue.builder().bool(value).build(); }
}
