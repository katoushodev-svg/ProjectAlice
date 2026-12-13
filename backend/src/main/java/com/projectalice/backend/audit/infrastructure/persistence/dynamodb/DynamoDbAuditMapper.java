package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import com.projectalice.backend.audit.application.port.AuditRepository.ClaimPurpose;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditEventType;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutbox.AuditEventSnapshot;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.domain.AuditSequence;
import com.projectalice.backend.audit.domain.AuditScope;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

public final class DynamoDbAuditMapper {
    private static final Set<String> SNAPSHOT_FIELDS = Set.of(
            "version", "eventId", "userId", "sequence", "eventType", "severity",
            "actorType", "actorId", "targetType", "targetId", "operationId", "recoveryId",
            "correlationId", "timestamp", "schemaVersion", "payload", "eventHash", "hashVersion", "scopeType", "payloadVersion");
    private static final Set<String> LEGACY_SNAPSHOT_FIELDS = Set.of(
            "version", "eventId", "userId", "sequence", "eventType", "severity", "actorType", "actorId",
            "targetType", "targetId", "operationId", "recoveryId", "correlationId", "timestamp",
            "schemaVersion", "payload", "eventHash", "hashVersion");
    private static final Set<String> SYSTEM_SNAPSHOT_FIELDS = Set.of(
            "version", "scopeType", "payloadVersion", "eventId", "sequence", "eventType", "severity",
            "actorType", "actorId", "targetType", "targetId", "operationId", "recoveryId",
            "correlationId", "timestamp", "schemaVersion", "payload", "eventHash", "hashVersion");

    private DynamoDbAuditMapper() {}

    public static Map<String, AttributeValue> sequenceItem(AuditSequence sequence) {
        Map<String, AttributeValue> item = new HashMap<>(DynamoDbAuditKeys.sequenceKey(sequence.scope(), sequence.userId()));
        item.put("itemType", s("AUDIT_SEQUENCE_COUNTER"));
        item.put("scopeType", s(sequence.scope().name()));
        if (sequence.userId() != null) item.put("userId", s(sequence.userId()));
        item.put("lastSequence", n(sequence.lastSequence()));
        item.put("version", n(sequence.version()));
        return item;
    }

    public static AuditSequence toSequence(Map<String, AttributeValue> item) {
        AuditScope scope = readScope(item);
        String userId = scope == AuditScope.USER ? requiredUserId(item) : null;
        if (scope == AuditScope.SYSTEM && item.containsKey("userId")) throw new IllegalArgumentException("SYSTEM sequence must omit userId");
        assertKey(item, DynamoDbAuditKeys.sequenceKey(scope, userId));
        return new AuditSequence(userId, requiredLong(item, "lastSequence"), requiredLong(item, "version"), scope);
    }

    public static Map<String, AttributeValue> outboxItem(AuditOutbox outbox) {
        Map<String, AttributeValue> item = new HashMap<>(
                DynamoDbAuditKeys.outboxKey(outbox.scope(), outbox.userId(), outbox.sequence(), outbox.eventId()));
        item.put("itemType", s("AUDIT_OUTBOX"));
        if (!outbox.legacyUserEncoding()) item.put("scopeType", s(outbox.scope().name()));
        item.put("eventId", s(outbox.eventId()));
        if (outbox.userId() != null) item.put("userId", s(outbox.userId()));
        item.put("sequence", n(outbox.sequence()));
        item.put("eventType", s(AuditEventType.fromValue(outbox.eventType()).name()));
        if (outbox.severity() != null) item.put("severity", s(outbox.severity()));
        item.put("timestamp", s(outbox.timestamp().toString()));
        item.put("schemaVersion", n(outbox.schemaVersion()));
        if (!outbox.legacyUserEncoding() && outbox.payloadVersion() > 0) item.put("payloadVersion", n(outbox.payloadVersion()));
        if (!outbox.legacyUserEncoding() && outbox.eventHash() != null) item.put("eventHash", s(outbox.eventHash()));
        if (!outbox.legacyUserEncoding() && outbox.hashVersion() != null) item.put("hashVersion", s(outbox.hashVersion()));
        if (outbox.payload() != null) item.put("payload", s(outbox.payload()));
        item.put("status", s(outbox.status().name()));
        item.put("attemptCount", n(outbox.attemptCount()));
        if (outbox.nextRetryAt() != null) item.put("nextRetryAtEpochMillis", n(outbox.nextRetryAt().toEpochMilli()));
        if (outbox.claimOwnerId() != null) item.put("claimOwnerId", s(outbox.claimOwnerId()));
        item.put("claimEpoch", n(outbox.claimEpoch()));
        if (outbox.leaseExpiresAt() != null) item.put("leaseExpiresAtEpochMillis", n(outbox.leaseExpiresAt().toEpochMilli()));
        if (outbox.lastErrorCode() != null) item.put("lastErrorCode", s(outbox.lastErrorCode()));
        item.put("updatedAt", s(outbox.updatedAt().toString()));
        if (outbox.eventSnapshot() != null) item.put("eventSnapshot", snapshotItem(outbox.eventSnapshot(), outbox.legacyUserEncoding()));
        if (outbox.claimPurpose() != null) item.put("claimPurpose", claimPurposeItem(outbox.claimPurpose()));
        if (outbox.status() == AuditOutboxStatus.COMPLETED) {
            item.put("expiresAtEpochSeconds", n(outbox.updatedAt().plusSeconds(7L * 24L * 60L * 60L).getEpochSecond()));
        }
        return item;
    }

    public static AuditOutbox toOutbox(Map<String, AttributeValue> item) {
        AuditScope scope = readScope(item);
        String userId = scope == AuditScope.USER ? requiredUserId(item) : null;
        if (scope == AuditScope.SYSTEM && item.containsKey("userId")) throw new IllegalArgumentException("SYSTEM outbox must omit userId");
        assertKey(item, DynamoDbAuditKeys.outboxKey(scope, userId, requiredLong(item, "sequence"), requiredString(item, "eventId")));
        return new AuditOutbox(
                requiredString(item, "eventId"), userId,
                requiredLong(item, "sequence"), AuditEventType.fromValue(requiredString(item, "eventType")).name(),
                optionalString(item, "severity"), Instant.parse(requiredString(item, "timestamp")),
                Math.toIntExact(requiredLong(item, "schemaVersion")), optionalString(item, "payload"),
                AuditOutboxStatus.valueOf(requiredString(item, "status")),
                (int) requiredLong(item, "attemptCount"),
                optionalEpochMillis(item, "nextRetryAtEpochMillis"),
                optionalString(item, "claimOwnerId"), optionalLong(item, "claimEpoch", 0),
                optionalEpochMillis(item, "leaseExpiresAtEpochMillis"),
                optionalString(item, "lastErrorCode"), Instant.parse(requiredString(item, "updatedAt")),
                item.containsKey("eventSnapshot") ? toSnapshot(item.get("eventSnapshot")) : null,
                item.containsKey("claimPurpose") ? toClaimPurpose(item.get("claimPurpose")) : null,
                scope, (int) optionalLong(item, "payloadVersion", 0),
                optionalString(item, "eventHash"), optionalString(item, "hashVersion"), !item.containsKey("scopeType"));
    }

    private static AttributeValue claimPurposeItem(String purpose) {
        try {
            return s(ClaimPurpose.valueOf(purpose).name());
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid or unsupported audit claim purpose");
        }
    }

    private static String toClaimPurpose(AttributeValue value) {
        if (value == null || value.s() == null || !value.equals(s(value.s()))) {
            throw new IllegalArgumentException("Invalid or unsupported audit claim purpose");
        }
        return claimPurposeItem(value.s()).s();
    }

    private static AttributeValue snapshotItem(AuditEventSnapshot snapshot, boolean legacyUserEncoding) {
        AuditEvent event = snapshot.event();
        Map<String, AttributeValue> fields = new HashMap<>();
        fields.put("version", n(snapshot.version()));
        if (!legacyUserEncoding) {
            fields.put("scopeType", s(event.scope().name()));
            fields.put("payloadVersion", n(event.payloadVersion()));
        }
        fields.put("eventId", s(event.eventId()));
        if (event.userId() != null) fields.put("userId", s(event.userId()));
        fields.put("sequence", n(event.sequence()));
        fields.put("eventType", s(event.eventType()));
        fields.put("severity", nullableString(event.severity()));
        fields.put("actorType", nullableString(event.actorType()));
        fields.put("actorId", nullableString(event.actorId()));
        fields.put("targetType", nullableString(event.targetType()));
        fields.put("targetId", nullableString(event.targetId()));
        fields.put("operationId", nullableString(event.operationId()));
        fields.put("recoveryId", nullableString(event.recoveryId()));
        fields.put("correlationId", nullableString(event.correlationId()));
        fields.put("timestamp", s(event.timestamp().toString()));
        fields.put("schemaVersion", n(event.schemaVersion()));
        fields.put("payload", nullableString(event.payload()));
        fields.put("eventHash", nullableString(event.eventHash()));
        fields.put("hashVersion", nullableString(event.hashVersion()));
        return AttributeValue.builder().m(fields).build();
    }

    /** Invalid or unknown snapshots must never be treated as absent or as known nulls. */
    private static AuditEventSnapshot toSnapshot(AttributeValue value) {
        try {
            if (value == null || !value.hasM() || !value.equals(AttributeValue.builder().m(value.m()).build())
                    || (!value.m().keySet().equals(SNAPSHOT_FIELDS) && !value.m().keySet().equals(SYSTEM_SNAPSHOT_FIELDS)
                    && !value.m().keySet().equals(LEGACY_SNAPSHOT_FIELDS))) {
                throw new IllegalArgumentException();
            }
            Map<String, AttributeValue> fields = value.m();
            boolean legacy = fields.keySet().equals(LEGACY_SNAPSHOT_FIELDS);
            AuditScope scope = legacy ? AuditScope.USER : AuditScope.valueOf(snapshotString(fields, "scopeType", false));
            if ((scope == AuditScope.USER && !legacy && !fields.keySet().equals(SNAPSHOT_FIELDS))
                    || (scope == AuditScope.SYSTEM && !fields.keySet().equals(SYSTEM_SNAPSHOT_FIELDS))) throw new IllegalArgumentException();
            int version = Math.toIntExact(snapshotLong(fields, "version"));
            if (version != AuditEventSnapshot.VERSION_1) throw new IllegalArgumentException();
            AuditEvent event = new AuditEvent(
                    snapshotString(fields, "eventId", false), scope == AuditScope.USER ? snapshotString(fields, "userId", false) : null,
                    snapshotLong(fields, "sequence"), snapshotString(fields, "eventType", false),
                    snapshotString(fields, "severity", true), snapshotString(fields, "actorType", true),
                    snapshotString(fields, "actorId", true), snapshotString(fields, "targetType", true),
                    snapshotString(fields, "targetId", true), snapshotString(fields, "operationId", true),
                    snapshotString(fields, "recoveryId", true), snapshotString(fields, "correlationId", true),
                    Instant.parse(snapshotString(fields, "timestamp", false)),
                    Math.toIntExact(snapshotLong(fields, "schemaVersion")),
                    snapshotString(fields, "payload", true), snapshotString(fields, "eventHash", true),
                    snapshotString(fields, "hashVersion", true), scope, legacy ? 0 : Math.toIntExact(snapshotLong(fields, "payloadVersion")));
            return new AuditEventSnapshot(version, event);
        } catch (RuntimeException exception) {
            // Do not expose snapshot contents in error messages or infer a replacement.
            throw new IllegalArgumentException("Invalid or unsupported audit event snapshot");
        }
    }

    private static String snapshotString(Map<String, AttributeValue> fields, String name, boolean nullable) {
        AttributeValue value = fields.get(name);
        if (nullable && AttributeValue.builder().nul(true).build().equals(value)) return null;
        if (value == null || value.s() == null || !value.equals(s(value.s()))) throw new IllegalArgumentException();
        return value.s();
    }

    private static long snapshotLong(Map<String, AttributeValue> fields, String name) {
        AttributeValue value = fields.get(name);
        if (value == null || value.n() == null) throw new IllegalArgumentException();
        long result = Long.parseLong(value.n());
        if (!value.equals(n(result))) throw new IllegalArgumentException();
        return result;
    }

    private static AttributeValue nullableString(String value) {
        return value == null ? AttributeValue.builder().nul(true).build() : s(value);
    }

    public static Map<String, AttributeValue> cursorItem(AuditDeliveryCursor cursor) {
        Map<String, AttributeValue> item = new HashMap<>(DynamoDbAuditKeys.cursorKey(cursor.scope(), cursor.userId()));
        item.put("itemType", s("AUDIT_DELIVERY_CURSOR"));
        item.put("scopeType", s(cursor.scope().name()));
        if (cursor.userId() != null) item.put("userId", s(cursor.userId()));
        item.put("lastDeliveredSequence", n(cursor.lastDeliveredSequence()));
        item.put("version", n(cursor.version()));
        return item;
    }

    public static AuditDeliveryCursor toCursor(Map<String, AttributeValue> item) {
        AuditScope scope = readScope(item);
        if (scope == AuditScope.SYSTEM && item.containsKey("userId")) throw new IllegalArgumentException("SYSTEM cursor must omit userId");
        assertKey(item, DynamoDbAuditKeys.cursorKey(scope, scope == AuditScope.USER ? requiredUserId(item) : null));
        return new AuditDeliveryCursor(scope == AuditScope.USER ? requiredUserId(item) : null,
                requiredLong(item, "lastDeliveredSequence"), requiredLong(item, "version"), scope);
    }

    public static Map<String, AttributeValue> eventItem(AuditEvent event) {
        Map<String, AttributeValue> item = new HashMap<>(DynamoDbAuditKeys.eventKey(event.scope(), event.userId(), event.timestamp(), event.eventId()));
        item.put("itemType", s("AUDIT_EVENT"));
        item.put("scopeType", s(event.scope().name()));
        item.put("eventId", s(event.eventId()));
        if (event.userId() != null) item.put("userId", s(event.userId()));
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
        if (event.payloadVersion() > 0) item.put("payloadVersion", n(event.payloadVersion()));
        if (event.payload() != null) item.put("payload", s(event.payload()));
        if (event.eventHash() != null) item.put("eventHash", s(event.eventHash()));
        if (event.hashVersion() != null) item.put("hashVersion", s(event.hashVersion()));
        return item;
    }

    public static AuditEvent toEvent(Map<String, AttributeValue> item) {
        AuditScope scope = readScope(item);
        String userId = scope == AuditScope.USER ? requiredUserId(item) : null;
        if (scope == AuditScope.SYSTEM && item.containsKey("userId")) throw new IllegalArgumentException("SYSTEM event must omit userId");
        assertKey(item, DynamoDbAuditKeys.eventKey(scope, userId, Instant.parse(requiredString(item, "timestamp")), requiredString(item, "eventId")));
        return new AuditEvent(
                requiredString(item, "eventId"), userId, requiredLong(item, "sequence"),
                AuditEventType.fromValue(requiredString(item, "eventType")).name(), optionalString(item, "severity"), optionalString(item, "actorType"),
                optionalString(item, "actorId"), optionalString(item, "targetType"), optionalString(item, "targetId"),
                optionalString(item, "operationId"), optionalString(item, "recoveryId"), optionalString(item, "correlationId"),
                Instant.parse(requiredString(item, "timestamp")), Math.toIntExact(requiredLong(item, "schemaVersion")),
                optionalString(item, "payload"), optionalString(item, "eventHash"), optionalString(item, "hashVersion"),
                scope, (int) optionalLong(item, "payloadVersion", 0));
    }

    private static AuditScope readScope(Map<String, AttributeValue> item) {
        AttributeValue value = item.get("scopeType");
        if (value == null) {
            if (requiredUserId(item) == null) throw new IllegalArgumentException("Legacy audit item requires userId");
            return AuditScope.USER;
        }
        if (value.s() == null || !value.equals(s(value.s()))) throw new IllegalArgumentException("Invalid audit scope");
        try { return AuditScope.valueOf(value.s()); }
        catch (IllegalArgumentException exception) { throw new IllegalArgumentException("Invalid audit scope", exception); }
    }
    private static void assertKey(Map<String, AttributeValue> item, Map<String, AttributeValue> expected) {
        if (!expected.get("pk").equals(item.get("pk")) || !expected.get("sk").equals(item.get("sk")))
            throw new IllegalArgumentException("Audit item key does not match its scope and identity");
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
        if (value == null || AttributeValue.builder().nul(true).build().equals(value)) return null;
        if (value.s() == null || !value.equals(s(value.s()))) {
            throw new IllegalArgumentException("Invalid string attribute: " + name);
        }
        return value.s();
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
