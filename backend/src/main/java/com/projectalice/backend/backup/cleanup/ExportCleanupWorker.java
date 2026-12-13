package com.projectalice.backend.backup.cleanup;

import com.projectalice.backend.recovery.application.DistributedLockService;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Reconciles due Export cleanup jobs; each external deletion is independently idempotent and durable. */
public final class ExportCleanupWorker {
    private static final int MAX_BATCH = 50;
    private final ExportCleanupRepository repository;
    private final ExportArtifactStore artifacts;
    private final ExportDekDestroyer deks;
    private final DistributedLockService locks;
    private final Clock clock;

    public ExportCleanupWorker(ExportCleanupRepository repository, ExportArtifactStore artifacts,
                               ExportDekDestroyer deks, DistributedLockService locks, Clock clock) {
        this.repository = Objects.requireNonNull(repository);
        this.artifacts = Objects.requireNonNull(artifacts);
        this.deks = Objects.requireNonNull(deks);
        this.locks = Objects.requireNonNull(locks);
        this.clock = Objects.requireNonNull(clock);
    }

    public RunResult runOnce() {
        Instant now = clock.instant();
        int attempted = 0, completed = 0, deferred = 0;
        for (ExportCleanupRepository.DueJob candidate : repository.dueJobs(now, MAX_BATCH)) {
            String ownerId = UUID.randomUUID().toString();
            var session = locks.open(candidate.userId(), ownerId, DistributedLockLease.Priority.RECOVERY);
            if (session.isEmpty()) { deferred++; continue; }
            try (var held = session.get()) {
                var lease = held.currentLease();
                var claimed = repository.claim(candidate.operationId(), lease, clock.instant());
                if (claimed.isEmpty()) { deferred++; continue; }
                attempted++;
                if (process(claimed.get(), held.currentLease())) completed++;
                else deferred++;
            }
        }
        return new RunResult(attempted, completed, deferred);
    }

    private boolean process(ExportCleanupJob job, DistributedLockLease lease) {
        boolean failed = false;
        if (!job.archiveDeleted()) {
            boolean archiveFailed = false;
            try {
                artifacts.deleteAndConfirmAbsent(job.artifactLocator());
            } catch (Exception failure) {
                archiveFailed = true;
            }
            if (!archiveFailed) {
                repository.recordArchiveDeleted(job, lease, clock.instant());
                job = repository.find(job.operationId());
            } else {
                failed = true;
            }
        }
        if (!job.dekDestroyed()) {
            boolean dekFailed = false;
            try {
                deks.destroyAndConfirmAbsent(job.dekReference());
            } catch (Exception failure) {
                dekFailed = true;
            }
            if (!dekFailed) {
                repository.recordDekDestroyed(job, lease, clock.instant());
                job = repository.find(job.operationId());
            } else {
                failed = true;
            }
        }
        if (failed) {
            retry(job.operationId(), lease);
            return false;
        }
        repository.complete(job, lease, clock.instant());
        return true;
    }

    private void retry(String operationId, DistributedLockLease lease) {
        ExportCleanupJob current = repository.find(operationId);
        int exponent = (int) Math.min(current.retryCount(), 6);
        long seconds = Math.min(3600L, 60L << exponent);
        repository.retry(current, lease, clock.instant(), clock.instant().plus(Duration.ofSeconds(seconds)));
    }

    public record RunResult(int attempted, int completed, int deferred) {}
}
