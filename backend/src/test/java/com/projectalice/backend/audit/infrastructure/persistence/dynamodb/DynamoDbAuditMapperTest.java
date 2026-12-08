package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.application.SystemAuditEventHashV1;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.domain.AuditSequence;
import com.projectalice.backend.audit.domain.AuditScope;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class DynamoDbAuditMapperTest {
    private static final Instant AT = Instant.parse("2026-10-01T00:00:00.123Z");

    @Test
    void sequenceKeyAndMapperRoundTrip() {
        AuditSequence sequence = new AuditSequence("user-1", 41, 7);
        Map<String, AttributeValue> item = DynamoDbAuditMapper.sequenceItem(sequence);

        assertEquals("USER#dXNlci0x#AUDIT#SEQUENCE", item.get("pk").s());
        assertEquals("COUNTER", item.get("sk").s());
        assertEquals("41", item.get("lastSequence").n());
        assertEquals("7", item.get("version").n());
        assertEquals(sequence, DynamoDbAuditMapper.toSequence(item));
    }

    @Test
    void outboxKeyUsesEightShardAndTwentyDigitSequence() {
        String eventId = UUID.randomUUID().toString();
        Map<String, AttributeValue> key = DynamoDbAuditKeys.outboxKey("user-1", 42, eventId);

        assertTrue(key.get("pk").s().matches("OUTBOX#AUDIT#SHARD#[0-7]{2}"));
        assertEquals(DynamoDbAuditKeys.outboxShard(eventId),
                Integer.parseInt(key.get("pk").s().substring(key.get("pk").s().length() - 2)));
        assertTrue(key.get("sk").s().contains("#SEQ#00000000000000000042#"));
        assertTrue(key.get("sk").s().endsWith("#" + eventId));
    }

    @Test
    void outboxMapperPreservesStatusRetryAndCompletedTtl() {
        AuditOutbox outbox = new AuditOutbox(
                "event-1", "user-1", 42, "OPERATION_CREATED", "INFO", AT, 1,
                "{\"operationId\":\"123\"}", AuditOutboxStatus.COMPLETED, 1,
                null, null, 0, null, null, AT);
        Map<String, AttributeValue> item = DynamoDbAuditMapper.outboxItem(outbox);

        assertEquals("PENDING", "PENDING");
        assertEquals("COMPLETED", item.get("status").s());
        assertEquals("1", item.get("attemptCount").n());
        assertEquals(Long.toString(AT.plusSeconds(7L * 24L * 60L * 60L).getEpochSecond()),
                item.get("expiresAtEpochSeconds").n());
        assertEquals(outbox, DynamoDbAuditMapper.toOutbox(item));
    }

    @Test
    void cursorMapperRoundTripAndAdvancementRejectsGap() {
        AuditDeliveryCursor cursor = new AuditDeliveryCursor("user-1", 41, 3);
        Map<String, AttributeValue> item = DynamoDbAuditMapper.cursorItem(cursor);

        assertEquals("USER#dXNlci0x#AUDIT#DELIVERY", item.get("pk").s());
        assertEquals("CURSOR", item.get("sk").s());
        assertEquals(cursor, DynamoDbAuditMapper.toCursor(item));
        assertEquals(42, cursor.advance(42).lastDeliveredSequence());
        assertThrows(IllegalArgumentException.class, () -> cursor.advance(43));
    }

    @Test
    void eventKeyMapperRoundTripAndSha256() {
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent(
                "event-1", "user-1", 42, "OPERATION_CREATED", "INFO",
                "SYSTEM", "user-1", "OPERATION", "operation-1", "operation-1", null,
                "corr-1", AT, 1, AuditEventHashV1.payloadV1("operation-1", "corr-1"),
                null, null));
        Map<String, AttributeValue> item = DynamoDbAuditMapper.eventItem(event);

        assertEquals("USER#user-1#AUDIT#202610", item.get("pk").s());
        assertEquals("2026-10-01T00:00:00.123Z#event-1", item.get("sk").s());
        assertEquals(event, DynamoDbAuditMapper.toEvent(item));
        assertEquals(64, event.eventHash().length());
        assertEquals(AuditEventHashV1.VERSION, event.hashVersion());
    }

    @Test
    void malformedAndBlankPayloadDataAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new AuditOutbox("event-1", "user-1", 0, "TYPE", "INFO", AT, 1,
                        null, AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, AT));
        assertThrows(IllegalArgumentException.class,
                () -> new AuditEvent("event-1", "", 1, "TYPE", "INFO", null, null,
                        null, null, null, null, null, AT, 1, "payload", null, null));
        assertThrows(IllegalArgumentException.class,
                () -> new AuditOutbox("event-1", "user-1", 1, "TYPE", "INFO", AT, 1,
                        " ", AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, AT));
    }

    @Test
    void systemScopeSequenceCursorEventAndOutboxUseDedicatedKeysAndRoundTripWithoutUserId() {
        AuditSequence sequence = new AuditSequence(null, 1, 1, AuditScope.SYSTEM);
        var sequenceItem = DynamoDbAuditMapper.sequenceItem(sequence);
        assertEquals("SYSTEM#SECURITY#AUDIT#SEQUENCE", sequenceItem.get("pk").s());
        assertFalse(sequenceItem.containsKey("userId"));
        assertEquals(sequence, DynamoDbAuditMapper.toSequence(sequenceItem));

        AuditEvent event = SystemAuditEventHashV1.withHash(new AuditEvent("system-event", null, 1,
                "SECURITY_AUTHENTICATION_REJECTED", "INFO", null, null, null, null, null, null,
                null, AT, 1, "{\"occurredAt\":\"2026-10-01T00:00:00.123000000Z\",\"reasonCode\":\"SECURITY_AUTHENTICATION_4010\"}",
                null, null, AuditScope.SYSTEM, 1));
        var eventItem = DynamoDbAuditMapper.eventItem(event);
        assertEquals(Map.of("pk", DynamoDbAuditKeys.s("SYSTEM#SECURITY#AUDIT#EVENT#system-event"),
                "sk", DynamoDbAuditKeys.s("EVENT")), Map.of("pk", eventItem.get("pk"), "sk", eventItem.get("sk")));
        assertFalse(eventItem.containsKey("userId"));
        assertEquals(event, DynamoDbAuditMapper.toEvent(eventItem));

        AuditOutbox outbox = new AuditOutbox(event.eventId(), null, 1, event.eventType(), event.severity(), AT, 1,
                event.payload(), AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, AT,
                new AuditOutbox.AuditEventSnapshot(1, event), "DELIVERY", AuditScope.SYSTEM, 1);
        var item = DynamoDbAuditMapper.outboxItem(outbox);
        assertEquals("SYSTEM#SEQ#00000000000000000001#system-event", item.get("sk").s());
        assertFalse(item.containsKey("userId"));
        assertEquals(SystemAuditEventHashV1.VERSION, item.get("hashVersion").s());
        assertEquals(outbox, DynamoDbAuditMapper.toOutbox(item));
        var cursor = new AuditDeliveryCursor(null, 1, 1, AuditScope.SYSTEM);
        assertEquals("SYSTEM#SECURITY#AUDIT#DELIVERY", DynamoDbAuditMapper.cursorItem(cursor).get("pk").s());
        assertEquals(cursor, DynamoDbAuditMapper.toCursor(DynamoDbAuditMapper.cursorItem(cursor)));
    }

    @Test
    void systemScopeItemWithUserIdOrWrongKeyIsRejectedInsteadOfInferred() {
        AuditEvent event = SystemAuditEventHashV1.withHash(new AuditEvent("system-event", null, 1,
                "SECURITY_AUTHENTICATION_REJECTED", "INFO", null, null, null, null, null, null,
                null, AT, 1, "{\"occurredAt\":\"2026-10-01T00:00:00.123000000Z\",\"reasonCode\":\"SECURITY_AUTHENTICATION_4010\"}",
                null, null, AuditScope.SYSTEM, 1));
        var item = new java.util.HashMap<>(DynamoDbAuditMapper.eventItem(event));
        item.put("userId", DynamoDbAuditKeys.s("fabricated"));
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditMapper.toEvent(item));
        item.remove("userId");
        item.put("pk", DynamoDbAuditKeys.s("USER#fake#AUDIT#202610"));
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditMapper.toEvent(item));
    }

    @Test
    void legacyUserOutboxSnapshotRoundTripsWithoutRewritingItsStoredShape() {
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent("legacy", "user-legacy", 1,
                "OPERATION_CREATED", "INFO", null, null, null, null, "op", null, "corr", AT, 1,
                AuditEventHashV1.payloadV1("op", "corr"), null, null));
        AuditOutbox current = new AuditOutbox(event.eventId(), event.userId(), 1, event.eventType(),
                event.severity(), AT, 1, event.payload(), AuditOutboxStatus.PENDING, 0, null, null, 0,
                null, null, AT, new AuditOutbox.AuditEventSnapshot(1, event), "DELIVERY");
        Map<String, AttributeValue> stored = new java.util.HashMap<>(DynamoDbAuditMapper.outboxItem(current));
        stored.remove("scopeType");
        stored.remove("eventHash");
        stored.remove("hashVersion");
        Map<String, AttributeValue> snapshot = new java.util.HashMap<>(stored.get("eventSnapshot").m());
        snapshot.remove("scopeType");
        snapshot.remove("payloadVersion");
        stored.put("eventSnapshot", AttributeValue.builder().m(snapshot).build());

        AuditOutbox legacy = DynamoDbAuditMapper.toOutbox(stored);
        assertTrue(legacy.legacyUserEncoding());
        assertEquals(stored, DynamoDbAuditMapper.outboxItem(legacy));
    }
}
