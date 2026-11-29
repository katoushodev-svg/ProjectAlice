package com.projectalice.backend.audit.application;

import java.util.Objects;

/** Worker delivery remains outside this repository-contract normalization step. */
public final class AuditOutboxWorker {
    public static final int LEASE_MILLIS = 60_000;
    public static final int HEARTBEAT_MILLIS = 20_000;
    public static final int POLLING_MILLIS = 300_000;
    public static final int PAGE_SIZE = 100;
    public static final int MAX_RETRY_ATTEMPTS = 5;

    public AuditOutboxWorker(Object repository, Object tableNames) {
        Objects.requireNonNull(repository);
        Objects.requireNonNull(tableNames);
    }

    public int processAllShards(String workerId, long nowEpochMillis) {
        throw new UnsupportedOperationException("Audit Outbox Worker delivery is not implemented");
    }
}
