package com.projectalice.backend.backup.cleanup;

import java.time.Instant;
import java.util.Objects;

/** Durable, content-free cleanup state for one MEMORY_EXPORT Operation. */
public record ExportCleanupJob(
        String operationId,
        String userId,
        long cryptoEpoch,
        String artifactLocator,
        String dekReference,
        boolean archiveDeleted,
        boolean dekDestroyed,
        boolean complete,
        Instant dueAt,
        long retryCount,
        String leaseOwner,
        String leaseFence,
        Instant leaseExpiresAt,
        long version) {

    public ExportCleanupJob {
        operationId = required(operationId, "operationId");
        userId = required(userId, "userId");
        if (cryptoEpoch < 1) throw new IllegalArgumentException("cryptoEpoch must be positive");
        artifactLocator = required(artifactLocator, "artifactLocator");
        dekReference = required(dekReference, "dekReference");
        Objects.requireNonNull(dueAt, "dueAt");
        if (retryCount < 0 || version < 1) throw new IllegalArgumentException("invalid cleanup counters");
        if (complete && (!archiveDeleted || !dekDestroyed))
            throw new IllegalArgumentException("cleanup cannot complete before both steps");
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > 1024) throw new IllegalArgumentException("invalid " + name);
        return value;
    }
}
