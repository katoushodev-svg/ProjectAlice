package com.projectalice.backend.audit.domain;

import java.util.Objects;

/** User-scoped, strictly monotonic audit sequence snapshot. */
public record AuditSequence(String userId, long lastSequence, long version, AuditScope scope) {
    public AuditSequence(String userId, long lastSequence, long version) { this(userId, lastSequence, version, AuditScope.USER); }
    public AuditSequence {
        Objects.requireNonNull(scope, "scope must not be null");
        if (scope == AuditScope.USER) Objects.requireNonNull(userId, "userId must not be null");
        if (scope == AuditScope.USER && userId.isBlank()) throw new IllegalArgumentException("userId must not be blank");
        if (scope == AuditScope.SYSTEM && userId != null) throw new IllegalArgumentException("SYSTEM sequence cannot have userId");
        if (lastSequence < 0) throw new IllegalArgumentException("lastSequence must not be negative");
        if (version < 1) throw new IllegalArgumentException("version must be positive");
    }

    public long nextSequence() {
        if (lastSequence == Long.MAX_VALUE) throw new IllegalStateException("Audit sequence overflow");
        return lastSequence + 1;
    }
}
