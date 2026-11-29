package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditEventType;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.domain.AuditSequence;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

public final class DynamoDbAuditMapper {
    private DynamoDbAuditMapper() {}

    public static Map<String, AttributeValue> sequenceItem(AuditSequence sequence) {
        Map<String, AttributeValue> item = new HashMap<>(DynamoDbAuditKeys.sequenceKey(sequence.userId()));
        item.put("itemType", s("AUDIT_SEQUENCE_COUNTER"));
        item.put("userId", s(sequence.userId()));
        item.put("lastSequence", n(sequence.lastSequence()));
        item.put("version", n(sequence.version()));
        return item;
    }

    public static AuditSequence toSequence(Map<String, AttributeValue> item) {
        return new AuditSequence(requiredUserId(item), requiredLong(item, "lastSequence"), requiredLong(item, "version"));
    }

    public static Map<String, AttributeValue> outboxItem(AuditOutbox outbox) {
        Map<String, AttributeValue> item = new HashMap<>(
                DynamoDbAuditKeys.outboxKey(outbox.userId(), outbox.sequence(), outbox.eventId()));
        item.put("itemType", s("AUDIT_OUTBOX"));
        item.put("eventId", s(outbox.eventId()));
        item.put("userId", s(outbox.userId()));
        item.put("sequence", n(outbox.sequence()));
        item.put("eventType", s(AuditEventType.fromValue(outbox.eventType()).name()));
        if (outbox.severity() != null) item.put("severity", s(outbox.severity()));
        item.put("timestamp", s(outbox.timestamp().toString()));
        item.put("schemaVersion", n(outbox.schemaVersion()));
        if (outbox.payload() != null) item.put("payload", s(outbox.payload()));
        item.put("status", s(outbox.status().name()));
        item.put("attemptCount", n(outbox.attemptCount()));
        if (outbox.nextRetryAt() != null) item.put("nextRetryAtEpochMillis", n(outbox.nextRetryAt().toEpochMilli()));
        if (outbox.claimOwnerId() != null) item.put("claimOwnerId", s(outbox.claimOwnerId()));
        item.put("claimEpoch", n(outbox.claimEpoch()));
        if (outbox.leaseExpiresAt() != null) item.put("leaseExpiresAtEpochMillis", n(outbox.leaseExpiresAt().toEpochMilli()));
        if (outbox.lastErrorCode() != null) item.put("lastErrorCode", s(outbox.lastErrorCode()));
        item.put("updatedAt", s(outbox.updatedAt().toString()));
        if (outbox.status() == AuditOutboxStatus.COMPLETED) {
            item.put("expiresAtEpochSeconds", n(outbox.updatedAt().plusSeconds(7L * 24L * 60L * 60L).getEpochSecond()));
        }
        return item;
    }

    public static AuditOutbox toOutbox(Map<String, AttributeValue> item) {
        return new AuditOutbox(
                requiredString(item, "eventId"), requiredString(item, "userId"),
                requiredLong(item, "sequence"), AuditEventType.fromValue(requiredString(item, "eventType")).name(),
                optionalString(item, "severity"), Instant.parse(requiredString(item, "timestamp")),
                (int) requiredLong(item, "schemaVersion"), optionalString(item, "payload"),
                AuditOutboxStatus.valueOf(requiredString(item, "status")),
                (int) requiredLong(item, "attemptCount"),
                optionalEpochMillis(item, "nextRetryAtEpochMillis"),
                optionalString(item, "claimOwnerId"), optionalLong(item, "claimEpoch", 0),
                optionalEpochMillis(item, "leaseExpiresAtEpochMillis"),
                optionalString(item, "lastErrorCode"), Instant.parse(requiredString(item, "updatedAt")));
    }

    public static Map<String, AttributeValue> cursorItem(AuditDeliveryCursor cursor) {
        Map<String, AttributeValue> item = new HashMap<>(DynamoDbAuditKeys.cursorKey(cursor.userId()));
        item.put("itemType", s("AUDIT_DELIVERY_CURSOR"));
        item.put("userId", s(cursor.userId()));
        item.put("lastDeliveredSequence", n(cursor.lastDeliveredSequence()));
        item.put("version", n(cursor.version()));
        return item;
    }

    public static AuditDeliveryCursor toCursor(Map<String, AttributeValue> item) {
        return new AuditDeliveryCursor(requiredUserId(item), requiredLong(item, "lastDeliveredSequence"), requiredLong(item, "version"));
    }

    public static Map<String, AttributeValue> eventItem(AuditEvent event) {
        Map<String, AttributeValue> item = new HashMap<>(DynamoDbAuditKeys.eventKey(event.userId(), event.timestamp(), event.eventId()));
        item.put("itemType", s("AUDIT_EVENT"));
        item.put("eventId", s(event.eventId()));
        item.put("userId", s(event.userId()));
        item.put("sequence", n(event.sequence()));
        item.put("eventType", s(AuditEventType.fromValue(event.eventType()).name()));
        if (event.severity() != null) item.put("severity", s(event.severity()));
        if (event.actorType() != null) item.put("actorType", s(event.actorType()));
        if (event.actorId() != null) item.put("actorId", s(event.actorId()));
        if (event.targetType() != null) item.put("targetType", s(event.targetType()));
        if (event.targetId() != null) item.put("targetId", s(event.targetId()));
        if (event.operationId() != null) item.put("operationId", s(event.operationId()));
        if (event.recoveryId() != null) item.put("recoveryId", s(event.recoveryId()));
        if (event.correlationId() != null) item.put("correlationId", s(event.correlationId()));
        item.put("timestamp", s(event.timestamp().toString()));
        item.put("schemaVersion", n(event.schemaVersion()));
        if (event.payload() != null) item.put("payload", s(event.payload()));
        if (event.eventHash() != null) item.put("eventHash", s(event.eventHash()));
        if (event.hashVersion() != null) item.put("hashVersion", s(event.hashVersion()));
        return item;
    }

    public static AuditEvent toEvent(Map<String, AttributeValue> item) {
        return new AuditEvent(
                requiredString(item, "eventId"), requiredString(item, "userId"), requiredLong(item, "sequence"),
                AuditEventType.fromValue(requiredString(item, "eventType")).name(), optionalString(item, "severity"), optionalString(item, "actorType"),
                optionalString(item, "actorId"), optionalString(item, "targetType"), optionalString(item, "targetId"),
                optionalString(item, "operationId"), optionalString(item, "recoveryId"), optionalString(item, "correlationId"),
                Instant.parse(requiredString(item, "timestamp")), (int) requiredLong(item, "schemaVersion"),
                optionalString(item, "payload"), optionalString(item, "eventHash"), optionalString(item, "hashVersion"));
    }

    public static String sha256(String canonicalJson) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String requiredUserId(Map<String, AttributeValue> item) {
        String value = optionalString(item, "userId");
        if (value == null) throw new IllegalArgumentException("Missing required userId attribute");
        return value;
    }
    private static String requiredString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.s() == null) throw new IllegalArgumentException("Missing required string attribute: " + name);
        return value.s();
    }
    private static String optionalString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        return value == null ? null : value.s();
    }
    private static long requiredLong(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.n() == null) throw new IllegalArgumentException("Missing required numeric attribute: " + name);
        return Long.parseLong(value.n());
    }
    private static long optionalLong(Map<String, AttributeValue> item, String name, long defaultValue) {
        AttributeValue value = item.get(name);
        return value == null || value.n() == null ? defaultValue : Long.parseLong(value.n());
    }
    private static Instant optionalEpochMillis(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        return value == null || value.n() == null ? null : Instant.ofEpochMilli(Long.parseLong(value.n()));
    }
    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
}
