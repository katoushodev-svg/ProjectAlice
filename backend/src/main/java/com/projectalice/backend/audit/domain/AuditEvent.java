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
        String hashVersion) {

    public AuditEvent {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(timestamp, "timestamp must not be null");
        if (sequence < 1) throw new IllegalArgumentException("sequence must be positive");
        if (schemaVersion < 1) throw new IllegalArgumentException("schemaVersion must be positive");
        if (payload != null && payload.isBlank()) throw new IllegalArgumentException("payload must not be blank");
        if (eventHash != null && eventHash.isBlank()) throw new IllegalArgumentException("eventHash must not be blank");
        if (eventId.isBlank()) throw new IllegalArgumentException("eventId must not be blank");
        if (userId.isBlank()) throw new IllegalArgumentException("userId must not be blank");
        if (eventType.isBlank()) throw new IllegalArgumentException("eventType must not be blank");
    }
}
