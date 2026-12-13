package com.projectalice.backend.audit.domain;

import java.time.Instant;
import java.util.Objects;

/** Durable audit delivery state, independent of audit event delivery retries. */
public record AuditOutbox(
        String eventId,
        String userId,
        long sequence,
        String eventType,
        String severity,
        Instant timestamp,
        int schemaVersion,
        String payload,
        AuditOutboxStatus status,
        int attemptCount,
        Instant nextRetryAt,
        String claimOwnerId,
        long claimEpoch,
        Instant leaseExpiresAt,
        String lastErrorCode,
        Instant updatedAt,
        AuditEventSnapshot eventSnapshot,
        String claimPurpose,
        AuditScope scope,
        int payloadVersion,
        String eventHash,
        String hashVersion,
        boolean legacyUserEncoding) {

    /** A complete, explicitly supplied event; null components are known nulls. */
    public record AuditEventSnapshot(int version, AuditEvent event) {
        public static final int VERSION_1 = 1;

        public AuditEventSnapshot {
            if (version != VERSION_1) throw new IllegalArgumentException("Unsupported audit event snapshot version");
            Objects.requireNonNull(event, "event must not be null");
        }

        @Override
        public String toString() {
            return "AuditEventSnapshot[version=" + version + ", event=<redacted>]";
        }
    }

    /** Legacy outboxes do not contain evidence for a complete event. */
    public AuditOutbox(String eventId, String userId, long sequence, String eventType,
            String severity, Instant timestamp, int schemaVersion, String payload,
            AuditOutboxStatus status, int attemptCount, Instant nextRetryAt,
            String claimOwnerId, long claimEpoch, Instant leaseExpiresAt,
            String lastErrorCode, Instant updatedAt) {
        this(eventId, userId, sequence, eventType, severity, timestamp, schemaVersion,
                payload, status, attemptCount, nextRetryAt, claimOwnerId, claimEpoch,
            leaseExpiresAt, lastErrorCode, updatedAt, null, null, AuditScope.USER, 0, null, null, false);
        }

        /** A snapshot-bearing outbox created before claim purpose was recorded. */
        public AuditOutbox(String eventId, String userId, long sequence, String eventType,
            String severity, Instant timestamp, int schemaVersion, String payload,
            AuditOutboxStatus status, int attemptCount, Instant nextRetryAt,
            String claimOwnerId, long claimEpoch, Instant leaseExpiresAt,
            String lastErrorCode, Instant updatedAt, AuditEventSnapshot eventSnapshot) {
        this(eventId, userId, sequence, eventType, severity, timestamp, schemaVersion,
            payload, status, attemptCount, nextRetryAt, claimOwnerId, claimEpoch,
            leaseExpiresAt, lastErrorCode, updatedAt, eventSnapshot, null, AuditScope.USER, 0,
            eventSnapshot == null ? null : eventSnapshot.event().eventHash(),
            eventSnapshot == null ? null : eventSnapshot.event().hashVersion(), false);
    }

    public AuditOutbox(String eventId, String userId, long sequence, String eventType, String severity,
            Instant timestamp, int schemaVersion, String payload, AuditOutboxStatus status, int attemptCount,
            Instant nextRetryAt, String claimOwnerId, long claimEpoch, Instant leaseExpiresAt,
            String lastErrorCode, Instant updatedAt, AuditEventSnapshot eventSnapshot, String claimPurpose) {
        this(eventId, userId, sequence, eventType, severity, timestamp, schemaVersion, payload, status,
                attemptCount, nextRetryAt, claimOwnerId, claimEpoch, leaseExpiresAt, lastErrorCode,
                updatedAt, eventSnapshot, claimPurpose, AuditScope.USER, 0,
                eventSnapshot == null ? null : eventSnapshot.event().eventHash(),
                eventSnapshot == null ? null : eventSnapshot.event().hashVersion(), false);
    }

    public AuditOutbox(String eventId, String userId, long sequence, String eventType, String severity,
            Instant timestamp, int schemaVersion, String payload, AuditOutboxStatus status, int attemptCount,
            Instant nextRetryAt, String claimOwnerId, long claimEpoch, Instant leaseExpiresAt,
            String lastErrorCode, Instant updatedAt, AuditEventSnapshot eventSnapshot, String claimPurpose,
            AuditScope scope, int payloadVersion) {
        this(eventId, userId, sequence, eventType, severity, timestamp, schemaVersion, payload, status,
                attemptCount, nextRetryAt, claimOwnerId, claimEpoch, leaseExpiresAt, lastErrorCode,
                updatedAt, eventSnapshot, claimPurpose, scope, payloadVersion,
                eventSnapshot == null ? null : eventSnapshot.event().eventHash(),
                eventSnapshot == null ? null : eventSnapshot.event().hashVersion(), false);
    }

    public AuditOutbox(String eventId, String userId, long sequence, String eventType, String severity,
            Instant timestamp, int schemaVersion, String payload, AuditOutboxStatus status, int attemptCount,
            Instant nextRetryAt, String claimOwnerId, long claimEpoch, Instant leaseExpiresAt,
            String lastErrorCode, Instant updatedAt, AuditEventSnapshot eventSnapshot, String claimPurpose,
            AuditScope scope, int payloadVersion, String eventHash, String hashVersion) {
        this(eventId, userId, sequence, eventType, severity, timestamp, schemaVersion, payload, status,
                attemptCount, nextRetryAt, claimOwnerId, claimEpoch, leaseExpiresAt, lastErrorCode,
                updatedAt, eventSnapshot, claimPurpose, scope, payloadVersion, eventHash, hashVersion, false);
    }

    public AuditOutbox {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        if (scope == AuditScope.USER) Objects.requireNonNull(userId, "userId must not be null for USER scope");
        if (scope == AuditScope.SYSTEM && userId != null) throw new IllegalArgumentException("SYSTEM scope must omit userId");
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        if (sequence < 1) throw new IllegalArgumentException("sequence must be positive");
        if (schemaVersion < 1) throw new IllegalArgumentException("schemaVersion must be positive");
        if (attemptCount < 0) throw new IllegalArgumentException("attemptCount must not be negative");
        if (payload != null && payload.isBlank()) throw new IllegalArgumentException("payload must not be blank");
        if ((eventHash == null) != (hashVersion == null) || (payloadVersion > 0 && eventHash == null))
            throw new IllegalArgumentException("eventHash and hashVersion must be paired");
        if (eventId.isBlank()) throw new IllegalArgumentException("eventId must not be blank");
        if (userId != null && userId.isBlank()) throw new IllegalArgumentException("userId must not be blank");
        if (eventType.isBlank()) throw new IllegalArgumentException("eventType must not be blank");
        if (payloadVersion < 0) throw new IllegalArgumentException("payloadVersion must not be negative");
        if (eventSnapshot != null) {
            AuditEvent event = eventSnapshot.event();
            if (!eventId.equals(event.eventId()) || !Objects.equals(userId, event.userId()) || scope != event.scope()
                    || sequence != event.sequence() || !eventType.equals(event.eventType())
                    || !timestamp.equals(event.timestamp()) || schemaVersion != event.schemaVersion()
                    || !Objects.equals(severity, event.severity())
                    || !Objects.equals(payload, event.payload()) || payloadVersion != event.payloadVersion()
                    || (hashVersion != null && (!Objects.equals(eventHash, event.eventHash()) || !Objects.equals(hashVersion, event.hashVersion())))) {
                throw new IllegalArgumentException("Audit event snapshot does not match outbox");
            }
        }
    }

    public AuditOutbox withStatus(AuditOutboxStatus nextStatus, Instant at) {
        Objects.requireNonNull(nextStatus, "nextStatus must not be null");
        return new AuditOutbox(eventId, userId, sequence, eventType, severity, timestamp,
                schemaVersion, payload, nextStatus, attemptCount, nextRetryAt,
            claimOwnerId, claimEpoch, leaseExpiresAt, lastErrorCode, at, eventSnapshot, claimPurpose, scope, payloadVersion, eventHash, hashVersion, legacyUserEncoding);
    }
}
