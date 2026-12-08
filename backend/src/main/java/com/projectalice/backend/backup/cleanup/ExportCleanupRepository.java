package com.projectalice.backend.backup.cleanup;

import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

public interface ExportCleanupRepository {
    record DueJob(String operationId, String userId) {}

    List<DueJob> dueJobs(Instant now, int limit);
    Optional<ExportCleanupJob> claim(String operationId, DistributedLockLease lease, Instant now);
    ExportCleanupJob find(String operationId);
    void recordArchiveDeleted(ExportCleanupJob job, DistributedLockLease lease, Instant now);
    void recordDekDestroyed(ExportCleanupJob job, DistributedLockLease lease, Instant now);
    void retry(ExportCleanupJob job, DistributedLockLease lease, Instant now, Instant nextAttempt);
    void complete(ExportCleanupJob job, DistributedLockLease lease, Instant now);

    /** Items are composed into TXL-027 by the Export terminalization transaction. */
    List<TransactWriteItem> enqueueActions(
            String userId, String operationId, long cryptoEpoch,
            String artifactLocator, String dekReference, Instant now);
}
