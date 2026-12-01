package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.application.port.AuditRepository.Claim;
import com.projectalice.backend.audit.application.port.AuditRepository.OutboxRef;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutbox.AuditEventSnapshot;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DynamoDbAuditDeliveryTransactionTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00.123Z");
    private static final UUID OWNER = UUID.fromString("d1b3d58f-d3be-42da-9fd8-835bc7a15f26");
    private static final AuditTableNames TABLES = new AuditTableNames("events", "coordination");

    @Test
    void buildsExactlyThreeOrderedActionsFromTheCompleteObservedSnapshot() {
        AuditOutbox outbox = outbox(1, true);
        var actions = DynamoDbAuditDeliveryTransaction.buildVerified(TABLES, outbox, claim(outbox), Optional.empty(), NOW);
        assertEquals(3, actions.size());
        var put = actions.get(0).put();
        assertEquals("events", put.tableName());
        assertEquals(DynamoDbAuditMapper.eventItem(outbox.eventSnapshot().event()), put.item());
        assertEquals("attribute_not_exists(pk) AND attribute_not_exists(sk)", put.conditionExpression());
        var update = actions.get(1).update();
        assertEquals("coordination", update.tableName());
        assertEquals(DynamoDbAuditKeys.outboxKey(outbox.userId(), 1, outbox.eventId()), update.key());
        assertTrue(update.conditionExpression().contains("#snapshot = :snapshot"));
        assertTrue(update.conditionExpression().contains("#purpose = :delivery"));
        assertTrue(update.conditionExpression().contains("#lease = :lease AND #lease > :now"));
        assertEquals(DynamoDbAuditMapper.outboxItem(outbox).get("eventSnapshot"), update.expressionAttributeValues().get(":snapshot"));
        assertEquals("DELIVERY", update.expressionAttributeValues().get(":delivery").s());
        assertEquals(Long.toString(NOW.plusSeconds(7 * 86400).getEpochSecond()), update.expressionAttributeValues().get(":expires").n());
        assertEquals(DynamoDbAuditMapper.cursorItem(new AuditDeliveryCursor(outbox.userId(), 1, 1)), actions.get(2).put().item());
        assertThrows(UnsupportedOperationException.class, () -> actions.clear());
    }

    @Test
    void secondSequenceRequiresTheObservedPreviousCursor() {
        AuditOutbox outbox = outbox(2, true);
        assertThrows(IllegalArgumentException.class, () -> build(outbox, claim(outbox), Optional.empty(), NOW));
        assertThrows(IllegalArgumentException.class, () -> build(outbox, claim(outbox),
                Optional.of(new AuditDeliveryCursor("wrong", 1, 1)), NOW));
        var actions = build(outbox, claim(outbox), Optional.of(new AuditDeliveryCursor(outbox.userId(), 1, 9)), NOW);
        assertNotNull(actions.get(2).update());
        assertEquals("10", actions.get(2).update().expressionAttributeValues().get(":nextVersion").n());
    }

    @Test
    void rejectsLegacyMissingSnapshotsMismatchedClaimsAndExpiredLease() {
        AuditOutbox outbox = outbox(1, true);
        Claim claim = claim(outbox);
        assertThrows(IllegalArgumentException.class, () -> build(outbox(1, false), claim, Optional.empty(), NOW));
        assertThrows(IllegalArgumentException.class, () -> build(outbox, new Claim(new OutboxRef("other", 1, "event"), OWNER, 2, claim.leaseExpiresAt()), Optional.empty(), NOW));
        assertThrows(IllegalArgumentException.class, () -> build(outbox, new Claim(new OutboxRef("user", 2, "event"), OWNER, 2, claim.leaseExpiresAt()), Optional.empty(), NOW));
        assertThrows(IllegalArgumentException.class, () -> build(outbox, new Claim(new OutboxRef("user", 1, "other"), OWNER, 2, claim.leaseExpiresAt()), Optional.empty(), NOW));
        assertThrows(IllegalArgumentException.class, () -> build(outbox, new Claim(claim.ref(), UUID.randomUUID(), 2, claim.leaseExpiresAt()), Optional.empty(), NOW));
        assertThrows(IllegalArgumentException.class, () -> build(outbox, new Claim(claim.ref(), OWNER, 1, claim.leaseExpiresAt()), Optional.empty(), NOW));
        assertThrows(IllegalArgumentException.class, () -> build(outbox, new Claim(claim.ref(), OWNER, 2, claim.leaseExpiresAt().plusSeconds(1)), Optional.empty(), NOW));
        assertThrows(IllegalArgumentException.class, () -> build(outbox, claim, Optional.empty(), claim.leaseExpiresAt()));
        assertThrows(IllegalArgumentException.class, () -> build(outbox.withStatus(AuditOutboxStatus.PENDING, NOW), claim, Optional.empty(), NOW));
    }

    @Test
    void snapshotMustMatchTheKnownOutboxFields() {
        AuditOutbox original = outbox(1, true);
        AuditEvent event = original.eventSnapshot().event();
        AuditEvent other = new AuditEvent("other", event.userId(), event.sequence(), event.eventType(), event.severity(),
                event.actorType(), event.actorId(), event.targetType(), event.targetId(), event.operationId(),
                event.recoveryId(), event.correlationId(), event.timestamp(), event.schemaVersion(), event.payload(),
                event.eventHash(), event.hashVersion());
        assertThrows(IllegalArgumentException.class, () -> new AuditOutbox(original.eventId(), original.userId(), 1,
                original.eventType(), original.severity(), original.timestamp(), 1, original.payload(), original.status(),
                0, null, original.claimOwnerId(), 2, original.leaseExpiresAt(), null, NOW, new AuditEventSnapshot(1, other)));
    }

    private static java.util.List<software.amazon.awssdk.services.dynamodb.model.TransactWriteItem> build(
            AuditOutbox outbox, Claim claim, Optional<AuditDeliveryCursor> cursor, Instant now) {
        return DynamoDbAuditDeliveryTransaction.buildVerified(TABLES, outbox, claim, cursor, now);
    }

    private static AuditOutbox outbox(long sequence, boolean snapshot) {
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent("event", "user", sequence,
                "OPERATION_CREATED", "INFO", "SYSTEM", "actor", "OPERATION", "target",
                "operation", null, "correlation", NOW, 1,
                AuditEventHashV1.payloadV1("operation", "correlation"), null, null));
        return new AuditOutbox(event.eventId(), event.userId(), sequence, event.eventType(), event.severity(), NOW, 1,
                event.payload(), AuditOutboxStatus.PROCESSING, 0, null, OWNER.toString(), 2, NOW.plusSeconds(60),
                null, NOW, snapshot ? new AuditEventSnapshot(1, event) : null);
    }

    private static Claim claim(AuditOutbox outbox) {
        return new Claim(new OutboxRef(outbox.userId(), outbox.sequence(), outbox.eventId()), OWNER, 2, outbox.leaseExpiresAt());
    }
}
