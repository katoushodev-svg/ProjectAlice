package com.projectalice.backend.operation.application;

import com.projectalice.backend.operation.application.idempotency.GenericOperationDigestSecretProvider;
import com.projectalice.backend.operation.application.idempotency.IdempotencyKeyV4;
import com.projectalice.backend.operation.application.idempotency.MemoryExportRequestDigest;
import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.recovery.application.DistributedLockService;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Accepts encrypted-memory export as an idempotent Generic Operation. */
public final class OperationIntakeService {
    private final OperationRepository operations;
    private final DistributedLockService locks;
    private final MemoryExportRequestDigest exportDigest;
    private final Clock clock;

    public OperationIntakeService(OperationRepository operations, DistributedLockService locks,
            GenericOperationDigestSecretProvider secrets, Clock clock) {
        this.operations = Objects.requireNonNull(operations);
        this.locks = Objects.requireNonNull(locks);
        this.exportDigest = new MemoryExportRequestDigest(Objects.requireNonNull(secrets));
        this.clock = Objects.requireNonNull(clock);
    }

    public OperationRepository.CreateResult export(String userId, String correlationId,
            String idempotencyKey, Map<String, Object> body) {
        IdempotencyKeyV4 key = IdempotencyKeyV4.parse(idempotencyKey);
        var now = clock.instant();
        var existing = operations.findBinding(userId, key.canonicalValue());
        if (existing.isPresent()) {
            var binding = existing.get();
            if (!(binding.cleanupComplete() && !now.isBefore(binding.expiresAt()))) {
                if (!MemoryExportRequestDigest.OPERATION_TYPE.equals(binding.operationType())
                        || binding.requestSchemaVersion() != MemoryExportRequestDigest.REQUEST_SCHEMA_VERSION)
                    throw new OperationRepository.IdempotencyConflictException("Idempotency request conflict");
                if (binding.digestVersion() != MemoryExportRequestDigest.DIGEST_VERSION)
                    throw new UnsupportedIdempotencyVersionException();
                String replayDigest = exportDigest.digestForVersion(body, binding.secretVersion()).digest();
                if (!MemoryExportRequestDigest.matches(binding.requestDigest(), replayDigest))
                    throw new OperationRepository.IdempotencyConflictException("Idempotency request conflict");
                return operations.find(new OperationId(binding.operationId()), userId)
                        .map(operation -> new OperationRepository.CreateResult(operation, true))
                        .orElseThrow(OperationIntakeService.OperationPersistenceUnavailableException::new);
            }
        }
        var digested = exportDigest.digest(body);
        var metadata = new OperationRepository.BindingMetadata(digested.requestSchemaVersion(),
                digested.digestVersion(), digested.secretVersion());
        try (var lock = locks.open(userId, UUID.randomUUID().toString(), DistributedLockLease.Priority.NORMAL)
                .orElseThrow(OperationIntakeService.OperationLockUnavailableException::new)) {
            var initial = Operation.create(OperationId.generate(), userId, MemoryExportRequestDigest.OPERATION_TYPE,
                    correlationId, now);
            return operations.create(initial, key.canonicalValue(), digested.digest(), metadata,
                    lock.currentLease(), now);
        }
    }

    public Operation get(String userId, String operationId) {
        return operations.find(new OperationId(operationId), userId)
                .orElseThrow(OperationNotFoundException::new);
    }

    public static final class UnsupportedIdempotencyVersionException extends RuntimeException {}
    public static final class OperationPersistenceUnavailableException extends RuntimeException {}
    public static final class OperationLockUnavailableException extends RuntimeException {}
    public static final class OperationNotFoundException extends RuntimeException {}
}
