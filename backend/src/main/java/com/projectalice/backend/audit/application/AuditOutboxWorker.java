package com.projectalice.backend.audit.application;

import com.projectalice.backend.audit.application.port.AuditRepository.UpdateOutcome;
import com.projectalice.backend.audit.application.port.AuditRepository.Claim;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditRepository;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Polling delivery path. Hash bypass is available only for isolated development/test use. */
public final class AuditOutboxWorker implements AutoCloseable {
    public static final int LEASE_MILLIS = 60_000;
    public static final int HEARTBEAT_MILLIS = 20_000;
    public static final int POLLING_MILLIS = 300_000;
    public static final int PAGE_SIZE = 100;
    public static final int MAX_RETRY_ATTEMPTS = 5;
    public static final int MAX_PARALLEL_SHARDS = 4;

    private static final Logger LOGGER = LoggerFactory.getLogger(AuditOutboxWorker.class);

    private final DynamoDbAuditRepository repository;
    private final AuditTableNames tableNames;
    private final UUID workerId;
    private final boolean allowUnverifiedHashForDevelopment;
    private final AuditBackoffPolicy backoffPolicy;
    private final ExecutorService shardExecutor;

    public AuditOutboxWorker(DynamoDbAuditRepository repository, AuditTableNames tableNames,
            UUID workerId, boolean allowUnverifiedHashForDevelopment) {
        this(repository, tableNames, workerId, allowUnverifiedHashForDevelopment,
                new AuditBackoffPolicy(java.time.Clock.systemUTC(), () -> java.util.concurrent.ThreadLocalRandom.current().nextDouble()));
    }

    public AuditOutboxWorker(DynamoDbAuditRepository repository, AuditTableNames tableNames,
            UUID workerId, boolean allowUnverifiedHashForDevelopment, AuditBackoffPolicy backoffPolicy) {
        this(repository, tableNames, workerId, allowUnverifiedHashForDevelopment, backoffPolicy,
                Executors.newFixedThreadPool(MAX_PARALLEL_SHARDS, task -> {
                    Thread thread = new Thread(task, "audit-outbox-shard-");
                    thread.setDaemon(true);
                    return thread;
                }));
    }

    public AuditOutboxWorker(DynamoDbAuditRepository repository, AuditTableNames tableNames,
            UUID workerId, boolean allowUnverifiedHashForDevelopment, AuditBackoffPolicy backoffPolicy,
            ExecutorService shardExecutor) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.tableNames = Objects.requireNonNull(tableNames, "tableNames must not be null");
        this.workerId = Objects.requireNonNull(workerId, "workerId must not be null");
        this.allowUnverifiedHashForDevelopment = allowUnverifiedHashForDevelopment;
        this.backoffPolicy = Objects.requireNonNull(backoffPolicy, "backoffPolicy must not be null");
        this.shardExecutor = Objects.requireNonNull(shardExecutor, "shardExecutor must not be null");
    }

    /** Poll each fixed shard once per invocation; each query is capped at 100 evaluated items. */
    public int processAllShards(String instanceId, long nowEpochMillis) {
        Objects.requireNonNull(instanceId, "instanceId must not be null");
        if (!workerId.toString().equals(instanceId)) throw new IllegalArgumentException("worker ID mismatch");
        Instant now = Instant.ofEpochMilli(nowEpochMillis);
        List<Future<Integer>> shardResults = new ArrayList<>(8);
        for (int shard = 0; shard < 8; shard++) {
            int selectedShard = shard;
            shardResults.add(shardExecutor.submit(() -> processShard(selectedShard, now)));
        }
        int delivered = 0;
        for (int shard = 0; shard < shardResults.size(); shard++) {
            try {
                delivered += shardResults.get(shard).get();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                shardResults.forEach(result -> result.cancel(true));
                LOGGER.warn("Audit outbox polling interrupted while waiting for shard work");
                break;
            } catch (ExecutionException exception) {
                LOGGER.error("Audit outbox shard processing failed; other shards continue", exception.getCause());
            }
        }
        return delivered;
    }

    private int processShard(int shard, Instant now) {
        try {
            var page = repository.pageOutboxShard(shard, PAGE_SIZE, null);
            int delivered = 0;
            for (AuditOutbox outbox : page.items()) {
                if (processCandidate(outbox, now) == UpdateOutcome.APPLIED) delivered++;
            }
            return delivered;
        } catch (RuntimeException exception) {
            LOGGER.error("Audit outbox shard processing failed; other shards continue", exception);
            return 0;
        }
    }

    /** Shared candidate entry point for polling and a future Streams adapter. */
    public UpdateOutcome processCandidate(AuditOutbox candidate, Instant now) {
        Objects.requireNonNull(candidate, "candidate must not be null");
        Objects.requireNonNull(now, "now must not be null");
        if (isHold(candidate) || (candidate.status() == AuditOutboxStatus.PROCESSING
                && candidate.leaseExpiresAt() != null
                && candidate.leaseExpiresAt().toEpochMilli() <= now.toEpochMilli())) {
            return reconcile(candidate, now);
        }
        var claim = candidate.status() == AuditOutboxStatus.PENDING && candidate.attemptCount() == 0
                ? repository.claimInitial(candidate, workerId, now)
                : candidate.status() == AuditOutboxStatus.RETRY_WAIT
                        ? repository.claimRetry(candidate, workerId, now)
                        : null;
        if (claim == null) return UpdateOutcome.NOT_ELIGIBLE;
        if (claim.outcome() != UpdateOutcome.APPLIED) return claim.outcome();
        if (candidate.eventSnapshot() == null) {
            return hold(claim.value(), "AUDIT_INTEGRITY_REVIEW_REQUIRED", now);
        }
        AuditEvent event = candidate.eventSnapshot().event();
        SystemAuditEventHashV1.Verification verification = AuditEventIntegrity.verify(event);
        if (verification != SystemAuditEventHashV1.Verification.VALID) {
            if (verification == SystemAuditEventHashV1.Verification.INVALID_EVENT) {
                UpdateOutcome outcome = repository.markFailed(claim.value(), "INVALID_EVENT", now);
                return outcome == UpdateOutcome.OUTCOME_UNKNOWN ? outcome : UpdateOutcome.NOT_ELIGIBLE;
            }
            return hold(claim.value(), "AUDIT_INTEGRITY_REVIEW_REQUIRED", now);
        }
        // Development mode cannot bypass V1 verification; it only preserves the configuration guard.
        if (!allowUnverifiedHashForDevelopment && (event.eventHash() == null || event.hashVersion() == null)) {
            return hold(claim.value(), "AUDIT_INTEGRITY_REVIEW_REQUIRED", now);
        }
        return repository.deliver(claim.value(), now, backoffPolicy);
    }

    private static boolean isHold(AuditOutbox outbox) {
        return outbox.status() == AuditOutboxStatus.RETRY_WAIT && outbox.nextRetryAt() == null
                && java.util.Set.of("AUDIT_CLASSIFICATION_UNKNOWN", "AUDIT_TRANSACTION_RESULT_UNKNOWN",
                        "AUDIT_INTEGRITY_REVIEW_REQUIRED").contains(outbox.lastErrorCode());
    }

    private UpdateOutcome reconcile(AuditOutbox candidate, Instant now) {
        var claim = repository.reclaimExpiredForReconciliation(candidate, workerId, now);
        if (claim.outcome() != UpdateOutcome.APPLIED) return claim.outcome();
        var fenced = claim.value();
        final com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditReconciliationReader.Snapshot snapshot;
        try {
            snapshot = repository.readReconciliation(fenced.ref(), candidate.timestamp());
        } catch (software.amazon.awssdk.core.exception.SdkException
                | IllegalStateException | IllegalArgumentException exception) {
            return reconciliationStateResult(repository.holdReconciliation(
                    fenced, "AUDIT_TRANSACTION_RESULT_UNKNOWN", now));
        }
        AuditOutbox current = snapshot.outbox().orElse(null);
        if (current == null || current.status() != AuditOutboxStatus.PROCESSING
                || current.claimEpoch() != fenced.epoch() || !workerId.toString().equals(current.claimOwnerId())
                || !"RECONCILIATION".equals(current.claimPurpose())) {
            return reconciliationStateResult(repository.holdReconciliation(
                    fenced, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now));
        }
        AuditEvent expected = current.eventSnapshot() == null ? null : current.eventSnapshot().event();
        if (expected == null) return reconciliationStateResult(repository.holdReconciliation(
                fenced, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now));
        if (snapshot.event().isPresent()) {
            AuditEvent actual = snapshot.event().get();
            if (!expected.equals(actual) || !expected.eventId().equals(current.eventId())
                    || !Objects.equals(expected.userId(), current.userId()) || expected.scope() != current.scope()
                    || expected.sequence() != current.sequence()) {
                return reconciliationStateResult(repository.holdReconciliation(
                        fenced, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now));
            }
            var verification = AuditEventIntegrity.verify(actual);
            if (verification == SystemAuditEventHashV1.Verification.INVALID_EVENT) {
                return reconciliationStateResult(repository.markFailedReconciliation(fenced, "INVALID_EVENT", now));
            }
            return reconciliationStateResult(repository.holdReconciliation(
                    fenced, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now));
        }
        long cursorSequence = snapshot.cursor().map(com.projectalice.backend.audit.domain.AuditDeliveryCursor::lastDeliveredSequence)
                .orElse(0L);
        if (cursorSequence < current.sequence() - 1L) {
            final java.util.Optional<AuditOutbox> predecessor;
            try {
                predecessor = current.scope() == com.projectalice.backend.audit.domain.AuditScope.SYSTEM
                        ? repository.findSystemOutboxForSequence(current.sequence() - 1L)
                        : repository.findOutboxForSequence(current.userId(), current.sequence() - 1L);
            } catch (software.amazon.awssdk.core.exception.SdkException | IllegalStateException | IllegalArgumentException exception) {
                return reconciliationStateResult(repository.holdReconciliation(
                        fenced, "AUDIT_TRANSACTION_RESULT_UNKNOWN", now));
            }
            if (predecessor.isPresent() && predecessor.get().status() != AuditOutboxStatus.COMPLETED) {
                // Keep the fencing lease; the next reconciliation pass can retry after the earlier sequence resolves.
                return UpdateOutcome.NOT_ELIGIBLE;
            }
            return reconciliationStateResult(repository.holdReconciliation(
                    fenced, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now));
        }
        if (cursorSequence != current.sequence() - 1L) {
            return reconciliationStateResult(repository.holdReconciliation(
                    fenced, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now));
        }
        if (AuditEventIntegrity.verify(expected) != SystemAuditEventHashV1.Verification.VALID) {
            return reconciliationStateResult(repository.holdReconciliation(
                    fenced, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now));
        }
        var deliveryClaim = repository.authorizeReconciledDelivery(fenced, candidate.timestamp(), now);
        if (deliveryClaim.outcome() != UpdateOutcome.APPLIED) return deliveryClaim.outcome();
        return repository.deliver(deliveryClaim.value(), now, backoffPolicy);
    }

    private static UpdateOutcome reconciliationStateResult(UpdateOutcome outcome) {
        return outcome == UpdateOutcome.APPLIED ? UpdateOutcome.NOT_ELIGIBLE : outcome;
    }

    private UpdateOutcome hold(Claim claim, String code, Instant now) {
        UpdateOutcome outcome = repository.hold(claim, code, now);
        return outcome == UpdateOutcome.OUTCOME_UNKNOWN ? outcome : UpdateOutcome.NOT_ELIGIBLE;
    }

    public AuditTableNames tableNames() { return tableNames; }
    public String workerInstanceId() { return workerId.toString(); }

    @Override
    public void close() {
        shardExecutor.shutdown();
        try {
            if (!shardExecutor.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)) {
                shardExecutor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            shardExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
