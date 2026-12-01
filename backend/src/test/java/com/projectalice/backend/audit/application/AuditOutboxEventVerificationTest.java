package com.projectalice.backend.audit.application;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class AuditOutboxEventVerificationTest {
    private static final Instant AT = Instant.parse("2026-11-29T12:00:00.123456789Z");

    private static AuditOutbox outbox() {
        return new AuditOutbox("event", "user", 1, "OPERATION_CREATED", "INFO", AT, 1,
                "{}", AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, AT);
    }

    private static AuditEvent event(String id, String user, long sequence, String type,
            String severity, Instant timestamp, int version, String payload) {
        return new AuditEvent(id, user, sequence, type, severity, null, null, null, null,
                null, null, null, timestamp, version, payload, null, null);
    }

    @Test
    void matchingPreservedFieldsNeverProveCompleteEventIdentity() {
        var event = event("event", "user", 1, "OPERATION_CREATED", "INFO", AT, 1, "{}");
        assertEquals(AuditOutboxEventVerification.Result.UNVERIFIABLE,
                AuditOutboxEventVerification.compareKnownFields(outbox(), event));
        assertEquals(AuditOutboxEventVerification.Result.UNVERIFIABLE,
                AuditOutboxEventVerification.compareKnownFields(null, event));
        assertEquals(AuditOutboxEventVerification.Result.UNVERIFIABLE,
                AuditOutboxEventVerification.compareKnownFields(outbox(), null));
    }

    @Test
    void mismatchInAnyPreservedFieldIsRejected() {
        AuditEvent[] changes = {
            event("other", "user", 1, "OPERATION_CREATED", "INFO", AT, 1, "{}"),
            event("event", "other", 1, "OPERATION_CREATED", "INFO", AT, 1, "{}"),
            event("event", "user", 2, "OPERATION_CREATED", "INFO", AT, 1, "{}"),
            event("event", "user", 1, "OPERATION_PROCESSING_STARTED", "INFO", AT, 1, "{}"),
            event("event", "user", 1, "OPERATION_CREATED", null, AT, 1, "{}"),
            event("event", "user", 1, "OPERATION_CREATED", "INFO", AT.plusNanos(1), 1, "{}"),
            event("event", "user", 1, "OPERATION_CREATED", "INFO", AT, 2, "{}"),
            event("event", "user", 1, "OPERATION_CREATED", "INFO", AT, 1, null)
        };
        for (AuditEvent change : changes) {
            assertEquals(AuditOutboxEventVerification.Result.MISMATCH,
                    AuditOutboxEventVerification.compareKnownFields(outbox(), change));
        }
    }

    @Test
    void absentOrExtraEventEvidenceCannotBecomeSuccessfulMatch() {
        AuditEvent event = new AuditEvent("event", "user", 1, "OPERATION_CREATED", "INFO",
                "SYSTEM", "someone", "OPERATION", "target", "operation", null, "correlation",
                AT, 1, "{}", "hash", "v1");
        assertEquals(AuditOutboxEventVerification.Result.UNVERIFIABLE,
                AuditOutboxEventVerification.compareKnownFields(outbox(), event));
    }

        @Test
        void missingOptionalOutboxAttributesAreUnknownNotAssumedNull() {
                AuditOutbox missing = new AuditOutbox("event", "user", 1, "OPERATION_CREATED", null, AT, 1,
                                null, AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, AT);
                var event = event("event", "user", 1, "OPERATION_CREATED", "INFO", AT, 1, "{}");
                assertEquals(AuditOutboxEventVerification.Result.UNVERIFIABLE,
                                AuditOutboxEventVerification.compareKnownFields(missing, event));
        }
}
