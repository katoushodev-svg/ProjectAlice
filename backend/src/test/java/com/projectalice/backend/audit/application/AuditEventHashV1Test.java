package com.projectalice.backend.audit.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditMapper;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AuditEventHashV1Test {
    private static final Instant AT = Instant.parse("2026-11-30T01:02:03.123456789Z");

    @Test
    void canonicalJsonIsDeterministicAndPayloadObjectKeyOrderDoesNotMatter() {
        AuditEvent first = hashed(event("{\"operationId\":\"op\",\"correlationId\":\"corr\"}"));
        AuditEvent reordered = hashed(event("{\"correlationId\":\"corr\",\"operationId\":\"op\"}"));

        assertEquals(AuditEventHashV1.canonicalJson(first), AuditEventHashV1.canonicalJson(first));
        assertEquals(AuditEventHashV1.canonicalJson(first), AuditEventHashV1.canonicalJson(reordered));
        assertEquals(first.eventHash(), reordered.eventHash());
        assertEquals("{\"actorId\":\"actor\",\"actorType\":\"SYSTEM\",\"correlationId\":\"corr\","
                        + "\"eventId\":\"event\",\"eventType\":\"OPERATION_CREATED\",\"operationId\":\"op\","
                        + "\"payload\":{\"correlationId\":\"corr\",\"operationId\":\"op\"},"
                        + "\"recoveryId\":null,\"schemaVersion\":1,\"sequence\":\"1\",\"severity\":\"INFO\","
                        + "\"targetId\":\"target\",\"targetType\":\"OPERATION\","
                        + "\"timestamp\":\"2026-11-30T01:02:03.123456789Z\",\"userId\":\"user\"}",
                AuditEventHashV1.canonicalJson(first));
        assertTrue(AuditEventHashV1.canonicalJson(first).contains("\"sequence\":\"1\""));
        assertTrue(AuditEventHashV1.canonicalJson(first).contains("2026-11-30T01:02:03.123456789Z"));
    }

    @Test
    void everySupportedHashFieldChangeIsDetected() {
        AuditEvent original = hashed(event(AuditEventHashV1.payloadV1("op", "corr")));
        for (AuditEvent changed : new AuditEvent[] {
                copy(original, "event-2", original.userId(), original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), "user-2", original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), original.userId(), 2, original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(),
                        AuditEventHashV1.payloadV1("op", "corr")),
                copy(original, original.eventId(), original.userId(), original.sequence(), "OPERATION_PROCESSING_STARTED", original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), "WARN",
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), original.severity(),
                        "USER", original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), "actor-2", original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), "MEMORY", original.targetId(), original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), "target-2", original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), "op-2",
                        original.recoveryId(), original.correlationId(), original.timestamp(), original.schemaVersion(),
                        AuditEventHashV1.payloadV1("op-2", "corr")),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        "recovery-2", original.correlationId(), original.timestamp(), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), "corr-2", original.timestamp(), original.schemaVersion(),
                        AuditEventHashV1.payloadV1("op", "corr-2")),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), original.correlationId(), original.timestamp().plusNanos(1), original.schemaVersion(), original.payload()),
                copy(original, original.eventId(), original.userId(), original.sequence(), original.eventType(), original.severity(),
                        original.actorType(), original.actorId(), original.targetType(), original.targetId(), original.operationId(),
                        original.recoveryId(), "corr-2", original.timestamp(), original.schemaVersion(),
                        AuditEventHashV1.payloadV1("op", "corr-2"))
        }) {
            assertEquals(AuditEventHashV1.Verification.MISMATCH, AuditEventHashV1.verify(changed));
        }
    }

    @Test
    void nullableMissingMapperAttributesBecomeCanonicalNullAndMaxSequenceIsAString() {
        AuditEvent event = hashed(new AuditEvent("event", "user", 1, "OPERATION_CREATED", null,
                null, "actor", "OPERATION", "target", "op", null, "corr", AT, 1,
                AuditEventHashV1.payloadV1("op", "corr"), null, null));
        Map<String, software.amazon.awssdk.services.dynamodb.model.AttributeValue> item =
                new HashMap<>(DynamoDbAuditMapper.eventItem(event));
        item.remove("severity");
        item.remove("actorType");
        AuditEvent restored = DynamoDbAuditMapper.toEvent(item);
        assertEquals(AuditEventHashV1.canonicalJson(event), AuditEventHashV1.canonicalJson(restored));
        assertEquals(AuditEventHashV1.Verification.VALID, AuditEventHashV1.verify(restored));
        assertTrue(AuditEventHashV1.canonicalJson(event).contains("\"severity\":null"));

        AuditEvent max = hashed(new AuditEvent("max", "user", Long.MAX_VALUE, "OPERATION_CREATED", null,
                null, null, null, null, "op", null, "corr", AT, 1,
                AuditEventHashV1.payloadV1("op", "corr"), null, null));
        assertTrue(AuditEventHashV1.canonicalJson(max).contains("\"sequence\":\"9223372036854775807\""));
        assertEquals(AuditEventHashV1.Verification.VALID, AuditEventHashV1.verify(max));
        assertEquals(AuditEventHashV1.Verification.INVALID_EVENT, AuditEventHashV1.verify(
                copy(event, event.eventId(), event.userId(), event.sequence(), event.eventType(), event.severity(),
                        event.actorType(), event.actorId(), event.targetType(), event.targetId(), event.operationId(),
                        event.recoveryId(), event.correlationId(), event.timestamp(), 2, event.payload())));
    }

    @Test
    void payloadRulesAndHashMetadataAreValidated() {
        assertEquals(AuditEventHashV1.Verification.INVALID_EVENT, verifyPayload("{bad}"));
        assertEquals(AuditEventHashV1.Verification.INVALID_EVENT,
                verifyPayload("{\"operationId\":\"op\",\"operationId\":\"op\",\"correlationId\":\"corr\"}"));
        assertEquals(AuditEventHashV1.Verification.INVALID_EVENT,
                verifyPayload("{\"operationId\":\"op\",\"correlationId\":\"corr\",\"extra\":1}"));
        assertEquals(AuditEventHashV1.Verification.INVALID_EVENT,
                verifyPayload("{\"operationId\":null,\"correlationId\":\"corr\"}"));
        assertEquals(AuditEventHashV1.Verification.INVALID_EVENT,
                verifyPayload("{\"operationId\":\"other\",\"correlationId\":\"corr\"}"));
        assertEquals(AuditEventHashV1.Verification.UNSUPPORTED_VERSION,
                AuditEventHashV1.verify(new AuditEvent("id", "user", 1, "OPERATION_CREATED", "INFO",
                        null, null, null, null, "op", null, "corr", AT, 1,
                        AuditEventHashV1.payloadV1("op", "corr"), "0".repeat(64), "SHA256_V1")));
        assertEquals(AuditEventHashV1.Verification.INVALID_EVENT,
                AuditEventHashV1.verify(new AuditEvent("id", "user", 1, "OPERATION_CREATED", "INFO",
                        null, null, null, null, "op", null, "corr", AT, 1,
                        AuditEventHashV1.payloadV1("op", "corr"), null, AuditEventHashV1.VERSION)));
        assertEquals(AuditEventHashV1.Verification.VERIFICATION_ERROR,
                AuditEventHashV1.verify(event(AuditEventHashV1.payloadV1("op", "corr"))));
    }

    @Test
    void payloadSerializerSafelyEscapesStringContent() {
        String operationId = "op\"\n\\";
        String correlationId = "corr\t😀";
        AuditEvent generated = hashed(new AuditEvent("event", "user", 1, "OPERATION_CREATED", null,
                null, null, null, null, operationId, null, correlationId, AT, 1,
                AuditEventHashV1.payloadV1(operationId, correlationId), null, null));
        assertEquals(AuditEventHashV1.Verification.VALID, AuditEventHashV1.verify(generated));
    }

    @Test
    void snapshotRoundTripRetainsHashAndTamperingIsRejected() {
        AuditEvent event = hashed(event(AuditEventHashV1.payloadV1("op", "corr")));
        AuditOutbox outbox = new AuditOutbox(event.eventId(), event.userId(), event.sequence(), event.eventType(),
                event.severity(), event.timestamp(), event.schemaVersion(), event.payload(), AuditOutboxStatus.PENDING,
                0, null, null, 0, null, null, AT,
                new AuditOutbox.AuditEventSnapshot(AuditOutbox.AuditEventSnapshot.VERSION_1, event));
        AuditEvent restored = DynamoDbAuditMapper.toOutbox(DynamoDbAuditMapper.outboxItem(outbox))
                .eventSnapshot().event();
        assertEquals(event.eventHash(), restored.eventHash());
        assertEquals(event.hashVersion(), restored.hashVersion());
        assertEquals(AuditEventHashV1.Verification.VALID, AuditEventHashV1.verify(restored));
        assertNotEquals(AuditEventHashV1.Verification.VALID,
                AuditEventHashV1.verify(copy(restored, restored.eventId(), restored.userId(), restored.sequence(),
                        restored.eventType(), restored.severity(), restored.actorType(), restored.actorId(),
                        restored.targetType(), restored.targetId(), restored.operationId(), restored.recoveryId(),
                        restored.correlationId(), restored.timestamp(), restored.schemaVersion(),
                        AuditEventHashV1.payloadV1("op", "other"))));
    }

    private static AuditEvent event(String payload) {
        return new AuditEvent("event", "user", 1, "OPERATION_CREATED", "INFO", "SYSTEM", "actor",
                "OPERATION", "target", "op", null, "corr", AT, 1, payload, null, null);
    }

    private static AuditEvent hashed(AuditEvent event) { return AuditEventHashV1.withHash(event); }

    private static AuditEventHashV1.Verification verifyPayload(String payload) {
        AuditEvent invalid = new AuditEvent("event", "user", 1, "OPERATION_CREATED", "INFO", "SYSTEM", "actor",
                "OPERATION", "target", "op", null, "corr", AT, 1, payload, "0".repeat(64),
                AuditEventHashV1.VERSION);
        return AuditEventHashV1.verify(invalid);
    }

    private static AuditEvent copy(AuditEvent e, String eventId, String userId, long sequence, String eventType,
            String severity, String actorType, String actorId, String targetType, String targetId,
            String operationId, String recoveryId, String correlationId, Instant timestamp,
            int schemaVersion, String payload) {
        return new AuditEvent(eventId, userId, sequence, eventType, severity, actorType, actorId,
                targetType, targetId, operationId, recoveryId, correlationId, timestamp,
                schemaVersion, payload, e.eventHash(), e.hashVersion());
    }
}
