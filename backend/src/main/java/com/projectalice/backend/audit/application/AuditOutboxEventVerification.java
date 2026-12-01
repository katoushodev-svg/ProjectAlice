package com.projectalice.backend.audit.application;

import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import java.util.Objects;

/** Checks the fields preserved in an outbox without inferring the remaining event fields. */
public final class AuditOutboxEventVerification {
    private AuditOutboxEventVerification() {}

    public enum Result { MISMATCH, UNVERIFIABLE }

    /**
     * A match on outbox fields is not proof of complete event identity: the outbox does
     * not independently preserve every event field. The caller must also verify the
     * stored primary key and obtain independent evidence for all remaining fields.
     */
    public static Result compareKnownFields(AuditOutbox outbox, AuditEvent event) {
        if (outbox == null || event == null) return Result.UNVERIFIABLE;
        if (!Objects.equals(outbox.eventId(), event.eventId())
                || !Objects.equals(outbox.userId(), event.userId())
                || outbox.sequence() != event.sequence()
                || !Objects.equals(outbox.eventType(), event.eventType())
                || (outbox.severity() != null && !Objects.equals(outbox.severity(), event.severity()))
                || !Objects.equals(outbox.timestamp(), event.timestamp())
                || outbox.schemaVersion() != event.schemaVersion()
                || (outbox.payload() != null && !Objects.equals(outbox.payload(), event.payload()))) {
            return Result.MISMATCH;
        }
        return Result.UNVERIFIABLE;
    }
}
