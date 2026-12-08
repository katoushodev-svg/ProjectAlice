package com.projectalice.backend.audit.application.port;

import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditSequence;
import com.projectalice.backend.audit.domain.AuditScope;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuditRepository {
    Optional<AuditSequence> findSequence(String userId);
    Optional<AuditOutbox> findOutbox(String userId, long sequence, String eventId);
    Optional<AuditDeliveryCursor> findCursor(String userId);
    Optional<AuditEvent> findEvent(String userId, java.time.Instant timestamp, String eventId);
    boolean saveEventIfAbsent(AuditEvent event);

    record OpaquePageCursor(String value) {}
    record OutboxPage(List<AuditOutbox> items, OpaquePageCursor nextCursor) {}

    OutboxPage pageOutboxShard(int shard, int limit, OpaquePageCursor cursor);

    record OutboxRef(String userId, long sequence, String eventId, AuditScope scope) {
        public OutboxRef(String userId, long sequence, String eventId) { this(userId, sequence, eventId, AuditScope.USER); }
        public OutboxRef {
            if (scope == null || (scope == AuditScope.USER && (userId == null || userId.isBlank()))
                    || (scope == AuditScope.SYSTEM && userId != null) || sequence < 1 || eventId == null || eventId.isBlank())
                throw new IllegalArgumentException("invalid audit outbox reference");
        }
    }

    enum ClaimPurpose { DELIVERY, RECONCILIATION }

    /** A normal claim; a delivery transaction must check ordering and claimPurpose=DELIVERY on the outbox. */
    record Claim(OutboxRef ref, UUID ownerId, long epoch, Instant leaseExpiresAt) {}

    /** A fence for reconciliation only, not a delivery claim. */
    record ReconciliationClaim(OutboxRef ref, UUID ownerId, long epoch, Instant leaseExpiresAt) {}

    /** NOT_ELIGIBLE describes the supplied observation, not the current database state.
     * OUTCOME_UNKNOWN requires a strong reread and reassessment before any further action. */
    enum UpdateOutcome { APPLIED, NOT_ELIGIBLE, OUTCOME_UNKNOWN }

    record UpdateResult<T>(UpdateOutcome outcome, T value) {}

    /** No method here authorizes delivery or establishes per-user sequence ordering. */
    UpdateResult<Claim> claimInitial(AuditOutbox observed, UUID workerId, Instant now);
    UpdateResult<Claim> claimRetry(AuditOutbox observed, UUID workerId, Instant now);
    UpdateResult<ReconciliationClaim> reclaimExpiredForReconciliation(
            AuditOutbox observed, UUID workerId, Instant now);
    /** Transfers a fenced reconciliation claim to delivery only after reads prove the event is absent and cursor is previous. */
    UpdateResult<Claim> authorizeReconciledDelivery(ReconciliationClaim claim, Instant timestamp, Instant now);
    UpdateOutcome holdReconciliation(ReconciliationClaim claim, String holdCode, Instant now);
    UpdateResult<Claim> heartbeat(Claim claim, Instant now);
    UpdateResult<ReconciliationClaim> heartbeatReconciliation(ReconciliationClaim claim, Instant now);
}
