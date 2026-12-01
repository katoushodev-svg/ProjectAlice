package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.application.port.AuditRepository.ClaimPurpose;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutbox.AuditEventSnapshot;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class DynamoDbAuditSnapshotMapperTest {
    private static final Instant AT = Instant.parse("2026-10-01T00:00:00.123456789Z");
    private static final Set<String> NULLABLE_FIELDS = Set.of("severity", "actorType", "actorId", "targetType",
            "targetId", "operationId", "recoveryId", "correlationId", "payload", "eventHash", "hashVersion");

    @Test
    void completeSnapshotRoundTripsEveryFieldAndNanoseconds() {
        AuditEvent event = new AuditEvent("event-1", "user-1", 42, "OPERATION_CREATED", "INFO",
                "SYSTEM", "actor-1", "OPERATION", "target-1", "operation-1", "recovery-1",
                "correlation-1", AT, 3, "{\"safe\":\"value\"}", "existing-hash", "existing-version");
        AuditOutbox outbox = outbox(event, new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event));
        Map<String, AttributeValue> item = DynamoDbAuditMapper.outboxItem(outbox);

        assertEquals("2026-10-01T00:00:00.123456789Z", item.get("eventSnapshot").m().get("timestamp").s());
        assertEquals(outbox, DynamoDbAuditMapper.toOutbox(item));
        assertEquals(event, DynamoDbAuditMapper.toOutbox(item).eventSnapshot().event());
        assertEquals(outbox.eventSnapshot(), outbox.withStatus(AuditOutboxStatus.COMPLETED, AT).eventSnapshot());
    }

    @Test
    void nullableFieldsAreExplicitNullsAndRoundTripAsKnownNulls() {
        AuditEvent event = nullEvent();
        AuditOutbox outbox = outbox(event, new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event));
        Map<String, AttributeValue> item = DynamoDbAuditMapper.outboxItem(outbox);
        Map<String, AttributeValue> fields = item.get("eventSnapshot").m();

        for (String name : NULLABLE_FIELDS) {
            assertEquals(AttributeValue.builder().nul(true).build(), fields.get(name), name);
        }
        assertEquals(outbox, DynamoDbAuditMapper.toOutbox(item));
    }

    @Test
    void legacyOutboxRemainsAbsentWithoutDerivingAnEvent() {
        AuditEvent event = nullEvent();
        AuditOutbox legacy = outbox(event, null);
        Map<String, AttributeValue> item = DynamoDbAuditMapper.outboxItem(legacy);

        assertFalse(item.containsKey("eventSnapshot"));
        assertFalse(item.containsKey("claimPurpose"));
        assertNull(DynamoDbAuditMapper.toOutbox(item).eventSnapshot());
        assertNull(DynamoDbAuditMapper.toOutbox(item).claimPurpose());
        assertNotEquals(legacy, outbox(event, new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event)));
        assertNull(legacy.withStatus(AuditOutboxStatus.PROCESSING, AT).eventSnapshot());
    }

    @Test
    void claimPurposesRoundTripAndSurviveStatusChangeAndFullRewrite() {
        AuditEvent event = nullEvent();
        AuditEventSnapshot snapshot = new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event);
        for (ClaimPurpose purpose : ClaimPurpose.values()) {
            for (AuditEventSnapshot optionalSnapshot : new AuditEventSnapshot[] {null, snapshot}) {
                AuditOutbox original = outboxWithPurpose(event, optionalSnapshot, purpose.name());
                Map<String, AttributeValue> item = DynamoDbAuditMapper.outboxItem(original);
                assertEquals(s(purpose.name()), item.get("claimPurpose"));
                AuditOutbox restored = DynamoDbAuditMapper.toOutbox(item);
                assertEquals(original, restored);
                AuditOutbox updated = restored.withStatus(AuditOutboxStatus.PROCESSING, AT.plusSeconds(1));
                assertEquals(purpose.name(), updated.claimPurpose());
                assertEquals(optionalSnapshot, updated.eventSnapshot());
                Map<String, AttributeValue> rewritten = DynamoDbAuditMapper.outboxItem(updated);
                assertEquals(s(purpose.name()), rewritten.get("claimPurpose"));
                assertEquals(updated, DynamoDbAuditMapper.toOutbox(rewritten));
            }
        }
    }

    @Test
    void legacyConstructorsAndMissingPurposeRemainUnknown() {
        AuditEvent event = nullEvent();
        AuditOutbox legacy = new AuditOutbox(event.eventId(), event.userId(), event.sequence(), event.eventType(),
                event.severity(), event.timestamp(), event.schemaVersion(), event.payload(),
                AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, AT);
        AuditOutbox snapshotLegacy = outbox(event, new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event));
        for (AuditOutbox original : new AuditOutbox[] {legacy, snapshotLegacy}) {
            Map<String, AttributeValue> item = DynamoDbAuditMapper.outboxItem(original);
            assertFalse(item.containsKey("claimPurpose"));
            AuditOutbox restored = DynamoDbAuditMapper.toOutbox(item);
            assertNull(restored.claimPurpose());
            assertEquals(original, restored);
            assertFalse(DynamoDbAuditMapper.outboxItem(restored.withStatus(AuditOutboxStatus.PROCESSING, AT))
                    .containsKey("claimPurpose"));
        }
    }

    @Test
    void malformedOrUnknownPurposeIsRejectedInsteadOfSilentlyErased() {
        Map<String, AttributeValue> original = snapshotOutboxItem();
        AttributeValue[] invalid = {
                s("UNKNOWN"), s("delivery"), s(""), n(1),
                AttributeValue.builder().nul(true).build(),
                AttributeValue.builder().s("DELIVERY").n("1").build()
        };
        for (AttributeValue value : invalid) {
            Map<String, AttributeValue> item = new HashMap<>(original);
            item.put("claimPurpose", value);
            assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditMapper.toOutbox(item));
        }
        Map<String, AttributeValue> nullValue = new HashMap<>(original);
        nullValue.put("claimPurpose", null);
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditMapper.toOutbox(nullValue));
        assertThrows(IllegalArgumentException.class,
                () -> DynamoDbAuditMapper.outboxItem(outboxWithPurpose(nullEvent(), null, "UNKNOWN")));
    }

    @Test
    void missingLegacyOptionalFieldsAreUnknownNotEvidenceOfNull() {
        AuditEvent event = new AuditEvent("event-1", "user-1", 42, "OPERATION_CREATED", "INFO",
                null, null, null, null, null, null, null, AT, 3, "known-payload", null, null);
        AuditOutbox outbox = new AuditOutbox(event.eventId(), event.userId(), event.sequence(), event.eventType(),
                event.severity(), event.timestamp(), event.schemaVersion(), event.payload(), AuditOutboxStatus.PENDING, 0,
                null, null, 0, null, null, AT, new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event));

        Map<String, AttributeValue> item = DynamoDbAuditMapper.outboxItem(outbox);
        assertEquals(s("INFO"), item.get("severity"));
        assertEquals(s("known-payload"), item.get("payload"));
        assertEquals(event, DynamoDbAuditMapper.toOutbox(item).eventSnapshot().event());
    }

    @Test
    void everyMissingComponentIsRejectedRatherThanInferred() {
        Map<String, AttributeValue> original = snapshotOutboxItem();
        for (String missing : original.get("eventSnapshot").m().keySet()) {
            Map<String, AttributeValue> fields = new HashMap<>(original.get("eventSnapshot").m());
            fields.remove(missing);
            Map<String, AttributeValue> item = new HashMap<>(original);
            item.put("eventSnapshot", map(fields));
            assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditMapper.toOutbox(item), missing);
        }
    }

    @Test
    void malformedAndUnsupportedSnapshotsAreRejectedWithoutLeakingContents() {
        Map<String, AttributeValue> original = snapshotOutboxItem();
        assertInvalid(original, "version", AttributeValue.builder().n("2").build());
        assertInvalid(original, "version", AttributeValue.builder().s("1").build());
        assertInvalid(original, "schemaVersion", AttributeValue.builder().n("4294967297").build());
        assertInvalid(original, "severity", AttributeValue.builder().nul(false).build());
        assertInvalid(original, "actorId", AttributeValue.builder().n("1").build());
        assertInvalid(original, "eventId", AttributeValue.builder().nul(true).build());
        assertInvalid(original, "timestamp", AttributeValue.builder().s("sensitive-invalid-timestamp").build());
        assertInvalid(original, "sequence", AttributeValue.builder().n("42").s("mixed").build());

        Map<String, AttributeValue> item = new HashMap<>(original);
        item.put("eventSnapshot", AttributeValue.builder().nul(true).build());
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditMapper.toOutbox(item));
        item.put("eventSnapshot", AttributeValue.builder().s("not-a-map").build());
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditMapper.toOutbox(item));
        Map<String, AttributeValue> fields = new HashMap<>(original.get("eventSnapshot").m());
        fields.put("unknownField", AttributeValue.builder().s("value").build());
        item.put("eventSnapshot", map(fields));
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditMapper.toOutbox(item));
        assertThrows(IllegalArgumentException.class, () -> new AuditEventSnapshot(2, nullEvent()));
    }

    @Test
    void snapshotMustAgreeWithAllKnownOutboxFields() {
        AuditEvent event = nullEvent();
        AuditEventSnapshot snapshot = new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event);
        Map<String, AttributeValue> original = DynamoDbAuditMapper.outboxItem(outbox(event, snapshot));
        Map<String, AttributeValue> mismatches = Map.of(
                "eventId", s("other"), "userId", s("other"), "sequence", n(43),
                "eventType", s("OPERATION_PROCESSING_STARTED"), "severity", s("INFO"),
                "timestamp", s("2026-10-01T00:00:00.123456788Z"), "schemaVersion", n(4),
                "payload", s("different"));
        mismatches.forEach((field, value) -> {
            Map<String, AttributeValue> item = new HashMap<>(original);
            item.put(field, value);
            assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditMapper.toOutbox(item), field);
        });
        Map<String, AttributeValue> overflow = new HashMap<>(original);
        overflow.put("schemaVersion", AttributeValue.builder().n("4294967299").build());
        assertThrows(ArithmeticException.class, () -> DynamoDbAuditMapper.toOutbox(overflow));
    }

    @Test
    void snapshotNullSeverityAndPayloadMustExactlyMatchOutbox() {
        AuditEvent event = new AuditEvent("event", "user", 1, "OPERATION_CREATED", null,
                null, null, null, null, null, null, null, AT, 1, null, null, null);
        AuditEventSnapshot snapshot = new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event);
        assertDoesNotThrow(() -> new AuditOutbox("event", "user", 1, "OPERATION_CREATED", null,
                AT, 1, null, AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, AT, snapshot));
        assertThrows(IllegalArgumentException.class, () -> new AuditOutbox("event", "user", 1,
                "OPERATION_CREATED", "INFO", AT, 1, null, AuditOutboxStatus.PENDING, 0,
                null, null, 0, null, null, AT, snapshot));
        assertThrows(IllegalArgumentException.class, () -> new AuditOutbox("event", "user", 1,
                "OPERATION_CREATED", null, AT, 1, "{}", AuditOutboxStatus.PENDING, 0,
                null, null, 0, null, null, AT, snapshot));
    }

    @Test
    void snapshotStringDoesNotExposeEventContents() {
        AuditEvent event = new AuditEvent("event-1", "user-1", 42, "OPERATION_CREATED", null,
                null, "sensitive-actor", null, null, null, null, null, AT, 3,
                "sensitive-payload", "sensitive-hash", null);
        String text = new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event).toString();
        assertFalse(text.contains("sensitive-"));
    }

    private static void assertInvalid(Map<String, AttributeValue> original, String name, AttributeValue value) {
        Map<String, AttributeValue> fields = new HashMap<>(original.get("eventSnapshot").m());
        fields.put(name, value);
        Map<String, AttributeValue> item = new HashMap<>(original);
        item.put("eventSnapshot", map(fields));
        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> DynamoDbAuditMapper.toOutbox(item), name);
        assertEquals("Invalid or unsupported audit event snapshot", exception.getMessage());
        assertNull(exception.getCause());
    }

    private static Map<String, AttributeValue> snapshotOutboxItem() {
        AuditEvent event = nullEvent();
        return DynamoDbAuditMapper.outboxItem(outbox(event, new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event)));
    }

    private static AuditEvent nullEvent() {
        return new AuditEvent("event-1", "user-1", 42, "OPERATION_CREATED", null,
                null, null, null, null, null, null, null, AT, 3, null, null, null);
    }

    private static AuditOutbox outbox(AuditEvent event, AuditEventSnapshot snapshot) {
        return new AuditOutbox(event.eventId(), event.userId(), event.sequence(), event.eventType(),
                event.severity(), event.timestamp(), event.schemaVersion(), event.payload(),
                AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, AT, snapshot);
    }

    private static AuditOutbox outboxWithPurpose(AuditEvent event, AuditEventSnapshot snapshot, String purpose) {
        return new AuditOutbox(event.eventId(), event.userId(), event.sequence(), event.eventType(),
                event.severity(), event.timestamp(), event.schemaVersion(), event.payload(),
                AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, AT, snapshot, purpose);
    }

    private static AttributeValue map(Map<String, AttributeValue> fields) {
        return AttributeValue.builder().m(fields).build();
    }

    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
}
