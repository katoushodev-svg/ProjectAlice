package com.projectalice.backend.audit.application;

/** Worker-level classification boundary; exact permanent/temporary rules are supplied by existing formal infrastructure policy. */
public enum AuditOutboxDeliveryFailureCategory {
    TEMPORARY,
    PERMANENT,
    UNKNOWN
}
