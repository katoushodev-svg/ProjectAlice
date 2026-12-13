package com.projectalice.backend.audit.domain;

import java.util.Objects;

/** User-scoped audit delivery cursor snapshot. */
public record AuditDeliveryCursor(String userId, long lastDeliveredSequence, long version, AuditScope scope) {
    public AuditDeliveryCursor(String userId, long lastDeliveredSequence, long version) { this(userId, lastDeliveredSequence, version, AuditScope.USER); }
    public AuditDeliveryCursor {
        Objects.requireNonNull(scope, "scope must not be null");
        if (scope == AuditScope.USER) Objects.requireNonNull(userId, "userId must not be null");
        if (scope == AuditScope.USER && userId.isBlank()) throw new IllegalArgumentException("userId must not be blank");
        if (scope == AuditScope.SYSTEM && userId != null) throw new IllegalArgumentException("SYSTEM cursor cannot have userId");
        if (lastDeliveredSequence < 0) throw new IllegalArgumentException("lastDeliveredSequence must not be negative");
        if (version < 1) throw new IllegalArgumentException("version must be positive");
    }

    public AuditDeliveryCursor advance(long sequence) {
        if (sequence != lastDeliveredSequence + 1) {
            throw new IllegalArgumentException("Delivery cursor can only advance to the next sequence");
        }
        if (version == Long.MAX_VALUE) throw new IllegalStateException("cursor version overflow");
        return new AuditDeliveryCursor(userId, sequence, version + 1, scope);
    }
}
