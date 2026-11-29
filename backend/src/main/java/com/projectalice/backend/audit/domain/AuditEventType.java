package com.projectalice.backend.audit.domain;

import java.util.Objects;

/** Formal audit event types; independent from OperationHistory.EventType. */
public enum AuditEventType {
    OPERATION_CREATED,
    OPERATION_PROCESSING_STARTED;

    public static AuditEventType fromValue(String value) {
        Objects.requireNonNull(value, "Audit event type must not be null");
        try {
            return AuditEventType.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Undefined audit event type: " + value, exception);
        }
    }
}
