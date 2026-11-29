package com.projectalice.backend.recovery.application;

import com.projectalice.backend.recovery.application.port.out.DistributedLockRepository;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Clock;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Auto-renewing lock handle; callers pass its fencing token to every protected write. */
public final class DistributedLockSession implements AutoCloseable {
    private final DistributedLockRepository repository;
    private final Clock clock;
    private final ScheduledFuture<?> renewalTask;
    private DistributedLockLease lease;
    private boolean ownershipLost;
    private boolean closed;

    DistributedLockSession(
            DistributedLockRepository repository,
            Clock clock,
            ScheduledExecutorService scheduler,
            DistributedLockLease initialLease) {
        this.repository = Objects.requireNonNull(repository);
        this.clock = Objects.requireNonNull(clock);
        this.lease = Objects.requireNonNull(initialLease);
        this.renewalTask = scheduler.scheduleAtFixedRate(
                this::renew, DistributedLockService.RENEW_INTERVAL.toSeconds(),
                DistributedLockService.RENEW_INTERVAL.toSeconds(), TimeUnit.SECONDS);
    }

    /** Strongly reads the current item before exposing the owner and fencing token. */
    public synchronized DistributedLockLease currentLease() {
        ensureOpen();
        if (ownershipLost || !repository.isCurrentOwner(lease, clock.instant())) {
            ownershipLost = true;
            throw new IllegalStateException("distributed lock ownership has been lost");
        }
        return lease;
    }

    public synchronized boolean ownershipLost() {
        return ownershipLost || closed;
    }

    private synchronized void renew() {
        if (closed || ownershipLost) return;
        try {
            var renewed = repository.renew(lease, clock.instant());
            if (renewed.isEmpty()) {
                ownershipLost = true;
                renewalTask.cancel(false);
            } else {
                lease = renewed.get();
            }
        } catch (RuntimeException persistenceFailure) {
            ownershipLost = true;
            renewalTask.cancel(false);
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("distributed lock session is closed");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        renewalTask.cancel(false);
        if (!ownershipLost) repository.release(lease);
    }
}
