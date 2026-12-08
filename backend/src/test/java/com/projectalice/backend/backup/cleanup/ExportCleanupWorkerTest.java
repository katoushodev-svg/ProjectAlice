package com.projectalice.backend.backup.cleanup;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.projectalice.backend.recovery.application.DistributedLockService;
import com.projectalice.backend.recovery.application.DistributedLockSession;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class ExportCleanupWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final DistributedLockLease LEASE = new DistributedLockLease(
            "owner-user", "worker-1", BigInteger.valueOf(10), NOW.plusSeconds(60), DistributedLockLease.Priority.RECOVERY);
    private final DistributedLockService locks = mock(DistributedLockService.class);
    private final DistributedLockSession session = mock(DistributedLockSession.class);
    private final FakeRepository repository = new FakeRepository(job(false, false));

    @BeforeEach void setup() {
        when(locks.open(anyString(), anyString(), eq(DistributedLockLease.Priority.RECOVERY))).thenReturn(Optional.of(session));
        when(session.currentLease()).thenReturn(LEASE);
    }

    @Test void deletesArchiveAndDekThenReleasesSlot() {
        AtomicInteger archive = new AtomicInteger(), dek = new AtomicInteger();
        var result = worker(locator -> archive.incrementAndGet(), reference -> dek.incrementAndGet()).runOnce();
        assertEquals(new ExportCleanupWorker.RunResult(1, 1, 0), result);
        assertEquals(1, archive.get()); assertEquals(1, dek.get());
        assertTrue(repository.job.complete()); assertTrue(repository.slotReleased);
    }

    @Test void archiveFailureDoesNotPreventIndependentDekCleanup() {
        var result = worker(locator -> { throw new IllegalStateException(); }, reference -> {}).runOnce();
        assertEquals(1, result.deferred());
        assertFalse(repository.job.archiveDeleted()); assertTrue(repository.job.dekDestroyed());
        assertFalse(repository.slotReleased);
    }

    @Test void dekFailureRetainsSuccessfulArchiveResultForRetry() {
        var result = worker(locator -> {}, reference -> { throw new IllegalStateException(); }).runOnce();
        assertEquals(1, result.deferred());
        assertTrue(repository.job.archiveDeleted()); assertFalse(repository.job.dekDestroyed());
        assertFalse(repository.slotReleased);
    }

    @Test void bothFailuresAreRecordedForRetryWithoutChangingOperationOutcome() {
        String before = repository.operationOutcome;
        var result = worker(locator -> { throw new IllegalStateException(); }, reference -> { throw new IllegalStateException(); }).runOnce();
        assertEquals(1, result.deferred()); assertFalse(repository.job.archiveDeleted()); assertFalse(repository.job.dekDestroyed());
        assertEquals(before, repository.operationOutcome); assertFalse(repository.slotReleased);
        assertEquals(1, repository.job.retryCount());
    }

    @Test void successfulStepIsNotRepeatedOnRecoveryRetry() {
        AtomicInteger archive = new AtomicInteger(), dek = new AtomicInteger();
        worker(locator -> archive.incrementAndGet(), reference -> { dek.incrementAndGet(); throw new IllegalStateException(); }).runOnce();
        var recovered = workerAt(locator -> archive.incrementAndGet(), reference -> dek.incrementAndGet(), NOW.plusSeconds(61)).runOnce();
        assertEquals(1, archive.get()); assertEquals(2, dek.get());
        assertEquals(1, recovered.completed()); assertTrue(repository.job.complete());
    }

    @Test void cleanupCompletionRequiresBothResultsAndDoesNotAlterOperation() {
        assertThrows(IllegalStateException.class, () -> repository.complete(repository.job, LEASE, NOW));
        assertFalse(repository.slotReleased);
        worker(locator -> {}, reference -> {}).runOnce();
        assertTrue(repository.slotReleased); assertEquals("SUCCESS", repository.operationOutcome);
    }

    @Test void staleFenceRejectsStepUpdateAndCannotReleaseCryptoSlot() {
        repository.rejectStepUpdates = true;
        assertThrows(SecurityException.class, () -> worker(locator -> {}, reference -> {}).runOnce());
        assertFalse(repository.job.archiveDeleted()); assertFalse(repository.slotReleased);
    }

    @Test void secondWorkerCannotClaimSameLeasedJob() {
        assertTrue(repository.claim("6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe", LEASE, NOW).isPresent());
        var otherLease = new DistributedLockLease("owner-user", "worker-2", BigInteger.valueOf(11),
                NOW.plusSeconds(60), DistributedLockLease.Priority.RECOVERY);
        assertTrue(repository.claim("6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe", otherLease, NOW).isEmpty());
    }

    @Test void dueSweepRecoversAnIncompleteJob() {
        assertEquals(1, worker(locator -> {}, reference -> {}).runOnce().completed());
    }

    @Test void missingDueTargetsAreNoOp() {
        repository.due = false;
        var result = worker(locator -> fail("must not delete"), reference -> fail("must not destroy")).runOnce();
        assertEquals(new ExportCleanupWorker.RunResult(0, 0, 0), result);
    }

    private ExportCleanupWorker worker(ExportArtifactStore artifacts, ExportDekDestroyer deks) {
        return workerAt(artifacts, deks, NOW);
    }
    private ExportCleanupWorker workerAt(ExportArtifactStore artifacts, ExportDekDestroyer deks, Instant now) {
        when(locks.open(anyString(), anyString(), eq(DistributedLockLease.Priority.RECOVERY))).thenReturn(Optional.of(session));
        when(session.currentLease()).thenReturn(new DistributedLockLease("owner-user", "worker-1", BigInteger.valueOf(10),
                now.plusSeconds(60), DistributedLockLease.Priority.RECOVERY));
        return new ExportCleanupWorker(repository, artifacts, deks, locks, Clock.fixed(now, ZoneOffset.UTC));
    }

    private static ExportCleanupJob job(boolean archive, boolean dek) {
        return new ExportCleanupJob("6c097fd7-1833-4cbf-9b71-e9ef95b3a9fe", "owner-user", 1, "opaque-artifact-ref", "opaque-dek-ref", archive, dek,
                false, NOW.minusSeconds(1), 0, null, null, null, 1);
    }
    private static ExportCleanupJob withSteps(ExportCleanupJob j, boolean archive, boolean dek) {
        return new ExportCleanupJob(j.operationId(), j.userId(), j.cryptoEpoch(), j.artifactLocator(), j.dekReference(), archive, dek,
                false, j.dueAt(), j.retryCount(), j.leaseOwner(), j.leaseFence(), j.leaseExpiresAt(), j.version());
    }

    private static final class FakeRepository implements ExportCleanupRepository {
        private ExportCleanupJob job;
        private boolean due = true, slotReleased, rejectStepUpdates;
        private String operationOutcome = "SUCCESS";
        private FakeRepository(ExportCleanupJob job) { this.job = job; }
        @Override public List<DueJob> dueJobs(Instant now, int limit) { return due && !job.complete() && !job.dueAt().isAfter(now) ? List.of(new DueJob(job.operationId(), job.userId())) : List.of(); }
        @Override public synchronized Optional<ExportCleanupJob> claim(String id, DistributedLockLease lease, Instant now) {
            if (job.complete() || job.dueAt().isAfter(now) || (job.leaseExpiresAt() != null && job.leaseExpiresAt().isAfter(now)
                    && !lease.fencingToken().toString().equals(job.leaseFence()))) return Optional.empty();
            job = new ExportCleanupJob(job.operationId(), job.userId(), job.cryptoEpoch(), job.artifactLocator(), job.dekReference(),
                    job.archiveDeleted(), job.dekDestroyed(), job.complete(), job.dueAt(), job.retryCount(),
                    lease.ownerId(), lease.fencingToken().toString(), lease.expiresAt(), job.version() + 1);
            return Optional.of(job);
        }
        @Override public synchronized ExportCleanupJob find(String id) { return job; }
        @Override public synchronized void recordArchiveDeleted(ExportCleanupJob j, DistributedLockLease l, Instant now) {
            fenced(j,l); job = next(true, job.dekDestroyed(), job.retryCount(), job.dueAt());
        }
        @Override public synchronized void recordDekDestroyed(ExportCleanupJob j, DistributedLockLease l, Instant now) {
            fenced(j,l); job = next(job.archiveDeleted(), true, job.retryCount(), job.dueAt());
        }
        @Override public synchronized void retry(ExportCleanupJob j, DistributedLockLease l, Instant now, Instant next) {
            fenced(j,l); job = new ExportCleanupJob(job.operationId(), job.userId(), job.cryptoEpoch(), job.artifactLocator(), job.dekReference(),
                    job.archiveDeleted(), job.dekDestroyed(), false, next, job.retryCount()+1, null, null, null, job.version()+1);
        }
        @Override public synchronized void complete(ExportCleanupJob j, DistributedLockLease l, Instant now) {
            if (!job.archiveDeleted() || !job.dekDestroyed()) throw new IllegalStateException();
            fenced(j,l); job = new ExportCleanupJob(job.operationId(), job.userId(), job.cryptoEpoch(), job.artifactLocator(), job.dekReference(),
                    true,true,true,job.dueAt(),job.retryCount(),null,null,null,job.version()+1); slotReleased=true;
        }
        @Override public List<software.amazon.awssdk.services.dynamodb.model.TransactWriteItem> enqueueActions(
                String u,String o,long epoch,String a,String d,Instant n) { return List.of(); }
        private void fenced(ExportCleanupJob j, DistributedLockLease l) {
            if (rejectStepUpdates || job.version()!=j.version() || !l.ownerId().equals(job.leaseOwner())
                    || !l.fencingToken().toString().equals(job.leaseFence())) throw new SecurityException("stale cleanup fence");
        }
        private ExportCleanupJob next(boolean a, boolean d, long retries, Instant dueAt) {
            return new ExportCleanupJob(job.operationId(), job.userId(), job.cryptoEpoch(), job.artifactLocator(), job.dekReference(),
                    a,d,false,dueAt,retries,job.leaseOwner(),job.leaseFence(),job.leaseExpiresAt(),job.version()+1);
        }
    }
}
