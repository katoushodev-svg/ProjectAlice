package com.projectalice.backend.operation.application.port;

import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationChange;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;

public interface OperationRepository {
    CreateResult create(OperationChange initial, String rawIdempotencyKey,
                        String digest, DistributedLockLease lease, Instant now);

    default CreateResult create(OperationChange initial, String canonicalIdempotencyKey,
                                String digest, BindingMetadata metadata,
                                DistributedLockLease lease, Instant now) {
        return create(initial, canonicalIdempotencyKey, digest, lease, now);
    }

    default Optional<BindingSnapshot> findBinding(String userId, String canonicalIdempotencyKey) {
        return Optional.empty();
    }

    Optional<Operation> find(OperationId operationId, String userId);

    OperationChange startProcessing(Operation operation, DistributedLockLease lease, Instant now);

    OperationChange persistChange(Operation operationBefore, OperationChange change,
                                  DistributedLockLease lease, Instant now);

    /** Atomically persists a terminal change with additional participants such as Export cleanup enqueue. */
    default OperationChange persistChange(Operation operationBefore, OperationChange change,
                                          DistributedLockLease lease, Instant now,
                                          List<TransactWriteItem> additionalActions) {
        if (additionalActions != null && !additionalActions.isEmpty())
            throw new UnsupportedOperationException("atomic additional transaction actions are not supported");
        return persistChange(operationBefore, change, lease, now);
    }

    record CreateResult(Operation operation, boolean replayed) {}

    record BindingMetadata(int requestSchemaVersion, int digestVersion, String secretVersion) {
        public BindingMetadata {
            if (requestSchemaVersion < 1 || digestVersion < 1 || secretVersion == null || secretVersion.isBlank())
                throw new IllegalArgumentException("invalid idempotency binding metadata");
        }
    }

    record BindingSnapshot(String operationId, String operationType, String requestDigest,
                           int requestSchemaVersion, int digestVersion, String secretVersion,
                           Instant expiresAt, boolean cleanupComplete) {}

    final class OperationConflictException extends RuntimeException {
        public OperationConflictException(String message) { super(message); }
        public OperationConflictException(String message, Throwable cause) { super(message, cause); }
    }

    final class IdempotencyConflictException extends RuntimeException {
        public IdempotencyConflictException(String message) { super(message); }
    }

    final class LegacyBindingConflictException extends RuntimeException {
        public LegacyBindingConflictException() { super("IDEMPOTENCY_BINDING_LEGACY_CONFLICT"); }
    }

    final class LockConflictException extends RuntimeException {
        public LockConflictException(String message) { super(message); }
    }
}
