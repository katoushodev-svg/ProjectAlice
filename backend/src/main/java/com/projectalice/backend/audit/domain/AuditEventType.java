package com.projectalice.backend.audit.domain;

import java.util.Objects;

/** Formal audit event types; independent from OperationHistory.EventType. */
public enum AuditEventType {
    OPERATION_CREATED,
    OPERATION_PROCESSING_STARTED,
    SECURITY_AUTHENTICATION_REJECTED,
    SECURITY_AUTHORIZATION_REJECTED,
    SECURITY_CREDENTIAL_REGISTERED,
    SECURITY_CREDENTIAL_ROTATED,
    SECURITY_CREDENTIAL_REVOKED,
    SECURITY_SESSION_ISSUED,
    SECURITY_SESSION_REVOKED,
    SECURITY_RECOVERY_SUCCEEDED,
    SECURITY_RECOVERY_FAILED,
    PRIVACY_PERMISSION_CHANGED,
    PRIVACY_DISPATCH_REJECTED,
    PRIVACY_DISPATCH_OUTCOME_UNKNOWN,
    SECURITY_WORKER_ACTION;

    public static AuditEventType fromValue(String value) {
        Objects.requireNonNull(value, "Audit event type must not be null");
        try {
            return AuditEventType.valueOf(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Undefined audit event type: " + value, exception);
        }
    }
}
