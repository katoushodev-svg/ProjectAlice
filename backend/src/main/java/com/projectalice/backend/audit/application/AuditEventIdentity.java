package com.projectalice.backend.audit.application;

import com.projectalice.backend.audit.domain.AuditEvent;
import java.util.Objects;

/** Compares event values only; it does not reconstruct events or verify stored keys. */
public final class AuditEventIdentity {
    private AuditEventIdentity() {}

    public enum Result { IDENTICAL, MISMATCH, UNVERIFIABLE }

    /**
     * Both values must be fully specified from independent evidence before calling this
     * method. A null component is a known null, not an unknown or reconstructed default.
     * If any component is unknown, the caller must treat the comparison as unverifiable
     * instead. A null event itself is unverifiable. Equality of key-derived values does
     * not verify the actual stored PK/SK, delivery state, or atomicity.
     */
    public static Result compareFullySpecified(AuditEvent expected, AuditEvent actual) {
        if (expected == null || actual == null) {
            return Result.UNVERIFIABLE;
        }
        return Objects.equals(expected, actual) ? Result.IDENTICAL : Result.MISMATCH;
    }
}