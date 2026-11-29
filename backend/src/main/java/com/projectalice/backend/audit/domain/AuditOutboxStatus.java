package com.projectalice.backend.audit.domain;

public enum AuditOutboxStatus {
    PENDING,
    PROCESSING,
    COMPLETED,
    RETRY_WAIT,
    FAILED
}
