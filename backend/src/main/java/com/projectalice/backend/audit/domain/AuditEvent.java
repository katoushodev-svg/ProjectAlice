package com.projectalice.backend.audit.domain;

import java.time.Instant;
import java.util.Objects;

/** Immutable audit evidence; payload must not contain Memory content or secrets. */
public record AuditEvent(
        String eventId,
        String userId,
        long sequence,
        String eventType,
        String severity,
        String actorType,
        String actorId,
        String targetType,
        String targetId,
        String operationId,
        String recoveryId,
        String correlationId,
        Instant timestamp,
        int schemaVersion,
        String payload,
        String eventHash,
        String hashVersion,
        AuditScope scope,
        int payloadVersion) {

    /** Source-compatible constructor for existing USER events and legacy callers. */
    public AuditEvent(String eventId, String userId, long sequence, String eventType, String severity,
            String actorType, String actorId, String targetType, String targetId, String operationId,
            String recoveryId, String correlationId, Instant timestamp, int schemaVersion, String payload,
            String eventHash, String hashVersion) {
        this(eventId, userId, sequence, eventType, severity, actorType, actorId, targetType, targetId,
                operationId, recoveryId, correlationId, timestamp, schemaVersion, payload, eventHash,
                hashVersion, AuditScope.USER, 0);
    }

    public AuditEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(scope, "scope must not be null");
        if (scope == AuditScope.USER) Objects.requireNonNull(userId, "userId must not be null for USER scope");
        if (scope == AuditScope.SYSTEM && userId != null) throw new IllegalArgumentException("SYSTEM scope must omit userId");
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        if (sequence < 1) throw new IllegalArgumentException("sequence must be positive");
        if (schemaVersion < 1) throw new IllegalArgumentException("schemaVersion must be positive");
        if (payload != null && payload.isBlank()) throw new IllegalArgumentException("payload must not be blank");
        if (eventHash != null && eventHash.isBlank()) throw new IllegalArgumentException("eventHash must not be blank");
        if (eventId.isBlank()) throw new IllegalArgumentException("eventId must not be blank");
        if (userId != null && userId.isBlank()) throw new IllegalArgumentException("userId must not be blank");
        if (eventType.isBlank()) throw new IllegalArgumentException("eventType must not be blank");
        if (payloadVersion < 0) throw new IllegalArgumentException("payloadVersion must not be negative");
    }
}
