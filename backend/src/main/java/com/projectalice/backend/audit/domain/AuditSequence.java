package com.projectalice.backend.audit.domain;

import java.util.Objects;

/** User-scoped, strictly monotonic audit sequence snapshot. */
public record AuditSequence(String userId, long lastSequence, long version) {
    public AuditSequence {
        Objects.requireNonNull(userId, "userId must not be null");
        if (userId.isBlank()) throw new IllegalArgumentException("userId must not be blank");
        if (lastSequence < 0) throw new IllegalArgumentException("lastSequence must not be negative");
        if (version < 1) throw new IllegalArgumentException("version must be positive");
    }

    public long nextSequence() {
        if (lastSequence == Long.MAX_VALUE) throw new IllegalStateException("Audit sequence overflow");
        return lastSequence + 1;
    }
}
