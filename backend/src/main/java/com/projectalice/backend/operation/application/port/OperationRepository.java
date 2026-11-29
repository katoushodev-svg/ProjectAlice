package com.projectalice.backend.operation.application.port;

import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationChange;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Instant;
import java.util.Optional;

public interface OperationRepository {
    CreateResult create(OperationChange initial, String rawIdempotencyKey,
                        String digest, DistributedLockLease lease, Instant now);

    Optional<Operation> find(OperationId operationId, String userId);

    OperationChange startProcessing(Operation operation, DistributedLockLease lease, Instant now);

    OperationChange persistChange(Operation operationBefore, OperationChange change,
                                  DistributedLockLease lease, Instant now);

    record CreateResult(Operation operation, boolean replayed) {}

    final class OperationConflictException extends RuntimeException {
        public OperationConflictException(String message) { super(message); }
        public OperationConflictException(String message, Throwable cause) { super(message, cause); }
    }

    final class IdempotencyConflictException extends RuntimeException {
        public IdempotencyConflictException(String message) { super(message); }
    }

    final class LockConflictException extends RuntimeException {
        public LockConflictException(String message) { super(message); }
    }
}
