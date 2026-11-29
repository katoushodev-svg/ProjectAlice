package com.projectalice.backend.recovery.application;

import com.projectalice.backend.recovery.application.port.out.DistributedLockRepository;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;

/** Coordinates bounded lock acquisition; a caller may start its Operation only after success. */
public final class DistributedLockService {
    public static final Duration LEASE = Duration.ofSeconds(60);
    public static final Duration RENEW_INTERVAL = Duration.ofSeconds(20);
    public static final Duration MAX_WAIT = Duration.ofSeconds(30);
    private static final Duration POLL_INTERVAL = Duration.ofMillis(250);

    private final DistributedLockRepository repository;
    private final Clock clock;
    private final Waiter waiter;
    private final ScheduledExecutorService renewalScheduler;

    public DistributedLockService(DistributedLockRepository repository, Clock clock) {
        this(repository, clock, DistributedLockService::sleep, null);
    }

    public DistributedLockService(DistributedLockRepository repository, Clock clock, Waiter waiter) {
        this(repository, clock, waiter, null);
    }

    public DistributedLockService(
            DistributedLockRepository repository, Clock clock, ScheduledExecutorService renewalScheduler) {
        this(repository, clock, DistributedLockService::sleep, renewalScheduler);
    }

    private DistributedLockService(
            DistributedLockRepository repository, Clock clock, Waiter waiter,
            ScheduledExecutorService renewalScheduler) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.waiter = Objects.requireNonNull(waiter, "waiter must not be null");
        this.renewalScheduler = renewalScheduler;
    }

    Optional<DistributedLockLease> acquire(
            String userId, String ownerId, DistributedLockLease.Priority priority) {
        Objects.requireNonNull(priority, "priority must not be null");
        new DistributedLockLease(userId, ownerId, java.math.BigInteger.ONE, clock.instant(), priority);
        Instant deadline = clock.instant().plus(MAX_WAIT);
        while (true) {
            Instant now = clock.instant();
            if (!now.isBefore(deadline)) {
                if (priority == DistributedLockLease.Priority.RECOVERY) {
                    repository.cancelRecoveryPriority(userId, ownerId);
                }
                return Optional.empty();
            }
            if (priority == DistributedLockLease.Priority.RECOVERY) {
                repository.requestRecoveryPriority(userId, ownerId, deadline, now);
            }
            Optional<DistributedLockLease> acquired = repository.tryAcquire(userId, ownerId, priority, now);
            if (acquired.isPresent()) return acquired;

            Duration remaining = Duration.between(now, deadline);
            try {
                waiter.waitFor(remaining.compareTo(POLL_INTERVAL) < 0 ? remaining : POLL_INTERVAL);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                if (priority == DistributedLockLease.Priority.RECOVERY) {
                    repository.cancelRecoveryPriority(userId, ownerId);
                }
                return Optional.empty();
            }
        }
    }

    public Optional<DistributedLockLease> renew(DistributedLockLease lease) {
        return repository.renew(Objects.requireNonNull(lease), clock.instant());
    }

    /** Acquires the lock and starts lease renewal at the accepted 20-second cadence. */
    public Optional<DistributedLockSession> open(
            String userId, String ownerId, DistributedLockLease.Priority priority) {
        if (renewalScheduler == null) {
            throw new IllegalStateException("distributed lock renewal scheduler is not configured");
        }
        return acquire(userId, ownerId, priority)
                .map(lease -> new DistributedLockSession(repository, clock, renewalScheduler, lease));
    }

    public boolean isCurrentOwner(DistributedLockLease lease) {
        return repository.isCurrentOwner(Objects.requireNonNull(lease), clock.instant());
    }

    public boolean release(DistributedLockLease lease) {
        return repository.release(Objects.requireNonNull(lease));
    }

    private static void sleep(Duration duration) throws InterruptedException {
        long millis = duration.toMillis();
        int nanos = (int) duration.minusMillis(millis).toNanos();
        Thread.sleep(millis, nanos);
    }

    @FunctionalInterface
    public interface Waiter {
        void waitFor(Duration duration) throws InterruptedException;
    }
}
