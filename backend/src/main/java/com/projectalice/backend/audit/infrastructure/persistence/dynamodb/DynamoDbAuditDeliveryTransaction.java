package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import com.projectalice.backend.audit.application.AuditEventIntegrity;
import com.projectalice.backend.audit.application.port.AuditRepository.Claim;
import com.projectalice.backend.audit.application.port.AuditRepository.OutboxRef;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.domain.AuditScope;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.Update;

/** Builds the atomic delivery transaction only for a Hash V1 verified snapshot. */
final class DynamoDbAuditDeliveryTransaction {
    private DynamoDbAuditDeliveryTransaction() {}

    static List<TransactWriteItem> buildVerified(
            AuditTableNames tables, AuditOutbox observed, Claim claim,
            Optional<AuditDeliveryCursor> cursor, Instant now) {
        Objects.requireNonNull(tables, "tables must not be null");
        Objects.requireNonNull(observed, "observed must not be null");
        Objects.requireNonNull(claim, "claim must not be null");
        Objects.requireNonNull(cursor, "cursor must not be null");
        Objects.requireNonNull(now, "now must not be null");
        Objects.requireNonNull(claim.ownerId(), "claim owner must not be null");
        Objects.requireNonNull(claim.leaseExpiresAt(), "claim lease must not be null");

        OutboxRef expected = new OutboxRef(observed.userId(), observed.sequence(), observed.eventId(), observed.scope());
        if (!expected.equals(claim.ref()) || observed.status() != AuditOutboxStatus.PROCESSING
                || !claim.ownerId().toString().equals(observed.claimOwnerId())
                || claim.epoch() < 1 || claim.epoch() != observed.claimEpoch()
                || observed.leaseExpiresAt() == null
                || !observed.leaseExpiresAt().equals(claim.leaseExpiresAt())
                || claim.leaseExpiresAt().toEpochMilli() <= now.toEpochMilli()) {
            throw new IllegalArgumentException("outbox and active claim must match");
        }
        if (observed.eventSnapshot() == null) {
            throw new IllegalArgumentException("complete event snapshot is required");
        }
        AuditEvent event = observed.eventSnapshot().event();
        if (AuditEventIntegrity.verify(event) != com.projectalice.backend.audit.application.SystemAuditEventHashV1.Verification.VALID
                || event.scope() != observed.scope() || !Objects.equals(event.userId(), observed.userId())
                || event.payloadVersion() != observed.payloadVersion()) {
            throw new IllegalArgumentException("A valid scoped Audit event is required for delivery");
        }
        // The domain validates the snapshot against all known outbox event fields.
        AttributeValue snapshot = DynamoDbAuditMapper.outboxItem(observed).get("eventSnapshot");
        Put eventPut = Put.builder().tableName(tables.eventTableName())
                .item(DynamoDbAuditMapper.eventItem(event))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();

        Map<String, String> names = new HashMap<>(Map.ofEntries(
                Map.entry("#pk", "pk"), Map.entry("#sk", "sk"),
                Map.entry("#user", "userId"), Map.entry("#sequence", "sequence"),
                Map.entry("#event", "eventId"), Map.entry("#status", "status"),
                Map.entry("#owner", "claimOwnerId"), Map.entry("#epoch", "claimEpoch"),
                Map.entry("#lease", "leaseExpiresAtEpochMillis"), Map.entry("#purpose", "claimPurpose"),
                Map.entry("#snapshot", "eventSnapshot"), Map.entry("#updated", "updatedAt"),
                Map.entry("#expires", "expiresAtEpochSeconds"), Map.entry("#type", "eventType"),
                Map.entry("#timestamp", "timestamp"), Map.entry("#schema", "schemaVersion"),
                Map.entry("#scopeType", "scopeType"), Map.entry("#payloadVersion", "payloadVersion"),
                Map.entry("#eventHash", "eventHash"), Map.entry("#hashVersion", "hashVersion"),
                Map.entry("#severity", "severity"), Map.entry("#payload", "payload")));
        Map<String, AttributeValue> values = new HashMap<>(Map.ofEntries(
                Map.entry(":sequence", DynamoDbAuditKeys.n(observed.sequence())),
                Map.entry(":event", DynamoDbAuditKeys.s(observed.eventId())),
                Map.entry(":processing", DynamoDbAuditKeys.s("PROCESSING")),
                Map.entry(":completed", DynamoDbAuditKeys.s("COMPLETED")),
                Map.entry(":owner", DynamoDbAuditKeys.s(claim.ownerId().toString())),
                Map.entry(":epoch", DynamoDbAuditKeys.n(claim.epoch())),
                Map.entry(":lease", DynamoDbAuditKeys.n(claim.leaseExpiresAt().toEpochMilli())),
                Map.entry(":now", DynamoDbAuditKeys.n(now.toEpochMilli())),
                Map.entry(":delivery", DynamoDbAuditKeys.s("DELIVERY")),
                Map.entry(":snapshot", snapshot),
                Map.entry(":updated", DynamoDbAuditKeys.s(now.toString())),
                Map.entry(":expires", DynamoDbAuditKeys.n(now.plusSeconds(7L * 24 * 60 * 60).getEpochSecond())),
                Map.entry(":type", DynamoDbAuditMapper.outboxItem(observed).get("eventType")),
                Map.entry(":timestamp", DynamoDbAuditKeys.s(observed.timestamp().toString())),
                Map.entry(":schema", DynamoDbAuditKeys.n(observed.schemaVersion()))));
        values.put(":scope", DynamoDbAuditKeys.s(observed.scope().name()));
        if (observed.scope() == AuditScope.USER) values.put(":user", DynamoDbAuditKeys.s(observed.userId()));
        if (observed.payloadVersion() > 0) values.put(":payloadVersion", DynamoDbAuditKeys.n(observed.payloadVersion()));
        if (observed.eventHash() != null) values.put(":eventHash", DynamoDbAuditKeys.s(observed.eventHash()));
        if (observed.hashVersion() != null) values.put(":hashVersion", DynamoDbAuditKeys.s(observed.hashVersion()));
        String condition = "attribute_exists(#pk) AND attribute_exists(#sk)"
                + (observed.scope() == AuditScope.USER
                    ? " AND #user = :user AND (attribute_not_exists(#scopeType) OR #scopeType = :scope)"
                    : " AND attribute_not_exists(#user) AND #scopeType = :scope")
                + " AND #sequence = :sequence AND #event = :event"
                + " AND #status = :processing AND #owner = :owner AND #epoch = :epoch"
                + " AND #lease = :lease AND #lease > :now AND #purpose = :delivery"
                + " AND #snapshot = :snapshot AND #type = :type AND #timestamp = :timestamp"
                + " AND #schema = :schema"
                + (observed.payloadVersion() > 0 ? " AND #payloadVersion = :payloadVersion" : " AND attribute_not_exists(#payloadVersion)")
                + (observed.eventHash() == null ? " AND attribute_not_exists(#eventHash)" : " AND #eventHash = :eventHash")
                + (observed.hashVersion() == null ? " AND attribute_not_exists(#hashVersion)" : " AND #hashVersion = :hashVersion")
                + optionalCondition("#severity", ":severity", observed.severity(), values)
                + optionalCondition("#payload", ":payload", observed.payload(), values);
        Update outboxUpdate = Update.builder().tableName(tables.coordinationTableName())
                .key(DynamoDbAuditKeys.outboxKey(observed.scope(), observed.userId(), observed.sequence(), observed.eventId()))
                .conditionExpression(condition)
                .updateExpression("SET #status = :completed, #updated = :updated, #expires = :expires")
                .expressionAttributeNames(names).expressionAttributeValues(values).build();
        return List.of(TransactWriteItem.builder().put(eventPut).build(),
                TransactWriteItem.builder().update(outboxUpdate).build(),
                DynamoDbAuditDeliveryCursorAction.build(tables, observed.scope(), observed.userId(), observed.sequence(), cursor));
    }

    private static String optionalCondition(String name, String key, String value,
            Map<String, AttributeValue> values) {
        if (value == null) return " AND attribute_not_exists(" + name + ")";
        values.put(key, DynamoDbAuditKeys.s(value));
        return " AND " + name + " = " + key;
    }
}
