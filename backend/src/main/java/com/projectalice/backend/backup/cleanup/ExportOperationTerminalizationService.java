package com.projectalice.backend.backup.cleanup;

import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationChange;
import com.projectalice.backend.operation.domain.OperationFailureType;
import com.projectalice.backend.operation.domain.OperationStatus;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

/** Atomically records a terminal MEMORY_EXPORT result and enqueues its independent cleanup job. */
public final class ExportOperationTerminalizationService {
    private static final String EXPORT = "MEMORY_EXPORT";
    private final OperationRepository operations;
    private final ExportCleanupRepository cleanup;
    private final Clock clock;

    public ExportOperationTerminalizationService(OperationRepository operations,
            ExportCleanupRepository cleanup, Clock clock) {
        this.operations = Objects.requireNonNull(operations);
        this.cleanup = Objects.requireNonNull(cleanup);
        this.clock = Objects.requireNonNull(clock);
    }

    public OperationChange finish(Operation operation, DistributedLockLease lease, DownloadResult result,
            List<TransactWriteItem> sessionOutcomeActions, long cryptoEpoch,
            String artifactLocator, String dekReference) {
        Objects.requireNonNull(operation);
        Objects.requireNonNull(lease);
        Objects.requireNonNull(result);
        List<TransactWriteItem> sessionActions = List.copyOf(Objects.requireNonNull(sessionOutcomeActions));
        if (sessionActions.isEmpty())
            throw new IllegalArgumentException("a conditional Export Session outcome update is required");
        if (!EXPORT.equals(operation.operationType()) || !operation.userId().equals(lease.userId()))
            throw new IllegalArgumentException("terminalization requires the matching MEMORY_EXPORT owner");
        if (operation.status() != OperationStatus.PROCESSING && operation.status() != OperationStatus.UNKNOWN)
            throw new IllegalStateException("only active Export operations can be terminalized");

        Instant now = clock.instant().isBefore(operation.updatedAt()) ? operation.updatedAt() : clock.instant();
        OperationChange terminal = result.success()
                ? operation.succeed(now, "EXPORT_DOWNLOAD_COMPLETED")
                : operation.fail(OperationFailureType.PERMANENT, "EXPORT_DOWNLOAD_FAILED", now, "EXPORT_DOWNLOAD_FAILED");
        var cleanupActions = cleanup.enqueueActions(operation.userId(), operation.operationId().value(),
                cryptoEpoch, artifactLocator, dekReference, now);
        List<TransactWriteItem> transactionActions = new ArrayList<>(sessionActions);
        transactionActions.addAll(cleanupActions);
        return operations.persistChange(operation, terminal, lease, now, transactionActions);
    }

    /** Terminal success requires both durable outcomes; failure is terminal only after a failure/expiry decision. */
    public record DownloadResult(boolean backendTransferSucceeded, boolean clientCompletionSucceeded,
                                 boolean terminalFailure) {
        public DownloadResult {
            if (clientCompletionSucceeded && !backendTransferSucceeded)
                throw new IllegalArgumentException("client completion cannot precede successful backend transfer");
            if (backendTransferSucceeded && clientCompletionSucceeded && terminalFailure)
                throw new IllegalArgumentException("successful download cannot also be failed");
            if (!(backendTransferSucceeded && clientCompletionSucceeded) && !terminalFailure)
                throw new IllegalArgumentException("download result is not terminal yet");
        }
        public boolean success() { return backendTransferSucceeded && clientCompletionSucceeded; }
    }
}
