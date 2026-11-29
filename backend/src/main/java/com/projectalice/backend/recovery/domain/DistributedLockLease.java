package com.projectalice.backend.recovery.domain;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;

/** Content-free lease returned by the distributed lock boundary. */
public record DistributedLockLease(
        String userId,
        String ownerId,
        BigInteger fencingToken,
        Instant expiresAt,
        Priority priority) {

    public DistributedLockLease {
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(ownerId, "ownerId must not be null");
        Objects.requireNonNull(fencingToken, "fencingToken must not be null");
        Objects.requireNonNull(expiresAt, "expiresAt must not be null");
        Objects.requireNonNull(priority, "priority must not be null");
        if (userId.isBlank() || userId.getBytes(StandardCharsets.UTF_8).length > 256) {
            throw new IllegalArgumentException("userId must contain 1 to 256 UTF-8 bytes");
        }
        if (ownerId.isBlank() || ownerId.length() > 128) {
            throw new IllegalArgumentException("ownerId must contain 1 to 128 characters");
        }
        if (fencingToken.signum() < 1) {
            throw new IllegalArgumentException("fencingToken must be positive");
        }
    }

    public enum Priority {
        NORMAL,
        RECOVERY
    }
}
