package com.projectalice.backend.recovery.application.port.out;

import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Instant;
import java.util.Optional;

/** Persistence boundary for the per-user distributed lock. */
public interface DistributedLockRepository {
    boolean requestRecoveryPriority(String userId, String ownerId, Instant pendingUntil, Instant now);

    void cancelRecoveryPriority(String userId, String ownerId);

    Optional<DistributedLockLease> tryAcquire(
            String userId, String ownerId, DistributedLockLease.Priority priority, Instant now);

    Optional<DistributedLockLease> renew(DistributedLockLease lease, Instant now);

    boolean release(DistributedLockLease lease);

    boolean isCurrentOwner(DistributedLockLease lease, Instant now);
}
