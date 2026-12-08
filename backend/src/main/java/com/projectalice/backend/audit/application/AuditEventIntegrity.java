package com.projectalice.backend.audit.application;

import com.projectalice.backend.audit.domain.AuditEvent;

/** Routes integrity verification without changing the existing User Operation Hash V1 contract. */
public final class AuditEventIntegrity {
    private AuditEventIntegrity() {}
    public static SystemAuditEventHashV1.Verification verify(AuditEvent event) {
        if (event != null && SystemAuditEventHashV1.VERSION.equals(event.hashVersion())) return SystemAuditEventHashV1.verify(event);
        AuditEventHashV1.Verification result = AuditEventHashV1.verify(event);
        return switch (result) {
            case VALID -> SystemAuditEventHashV1.Verification.VALID;
            case MISMATCH -> SystemAuditEventHashV1.Verification.MISMATCH;
            case UNSUPPORTED_VERSION -> SystemAuditEventHashV1.Verification.UNSUPPORTED_VERSION;
            case INVALID_EVENT -> SystemAuditEventHashV1.Verification.INVALID_EVENT;
            case VERIFICATION_ERROR -> SystemAuditEventHashV1.Verification.VERIFICATION_ERROR;
        };
    }
}
