package com.projectalice.backend.operation.domain;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** Immutable Operation aggregate; persistence, locks, and work-unit checkpoints live outside this domain. */
public final class Operation {

    public static final int MAX_AUTOMATIC_RETRIES = 5;
    public static final Duration CANCELLATION_STOP_TIMEOUT = Duration.ofSeconds(60);
    public static final Duration TERMINAL_RETENTION = Duration.ofDays(90);

    private final OperationId operationId;
    private final String userId;
    private final String operationType;
    private final String correlationId;
    private final OperationStatus status;
    private final OperationFailureType failureType;
    private final long version;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final Instant startedAt;
    private final Instant terminalAt;
    private final int automaticRetryCount;
    private final int manualRetryCount;
    private final Instant lastRetryAt;
    private final String failureCode;
    private final Instant failureOccurredAt;
    private final boolean cancellationRequested;
    private final Instant cancellationRequestedAt;
    private final String cancellationRequestedBy;
    private final Instant expiresAt;

    private Operation(
            OperationId operationId, String userId, String operationType, String correlationId,
            OperationStatus status, OperationFailureType failureType, long version,
            Instant createdAt, Instant updatedAt, Instant startedAt, Instant terminalAt,
            int automaticRetryCount, int manualRetryCount, Instant lastRetryAt,
            String failureCode, Instant failureOccurredAt, boolean cancellationRequested,
            Instant cancellationRequestedAt, String cancellationRequestedBy, Instant expiresAt) {
        this.operationId = Objects.requireNonNull(operationId, "operationId must not be null");
        this.userId = required(userId, "userId");
        if (userId.getBytes(StandardCharsets.UTF_8).length > 256) {
            throw new IllegalArgumentException("userId must be at most 256 UTF-8 bytes");
        }
        this.operationType = required(operationType, "operationType");
        this.correlationId = required(correlationId, "correlationId");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.failureType = failureType;
        this.version = version;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        this.startedAt = startedAt;
        this.terminalAt = terminalAt;
        this.automaticRetryCount = automaticRetryCount;
        this.manualRetryCount = manualRetryCount;
        this.lastRetryAt = lastRetryAt;
        this.failureCode = failureCode;
        this.failureOccurredAt = failureOccurredAt;
        this.cancellationRequested = cancellationRequested;
        this.cancellationRequestedAt = cancellationRequestedAt;
        this.cancellationRequestedBy = cancellationRequestedBy;
        this.expiresAt = expiresAt;
        validateInvariants();
    }

    public static OperationChange create(
            OperationId operationId, String userId, String operationType,
            String correlationId, Instant createdAt) {
        Instant at = Objects.requireNonNull(createdAt, "createdAt must not be null");
        Operation operation = new Operation(operationId, userId, operationType, correlationId,
                OperationStatus.PENDING, null, 1, at, at, null, null,
                0, 0, null, null, null, false, null, null, null);
        OperationHistory history = OperationHistory.create(operationId, null,
                OperationStatus.PENDING, 0, OperationHistory.EventType.CREATED, at,
                "OPERATION_CREATED", null, null, correlationId, null);
        return new OperationChange(operation, history);
    }

    public static Operation reconstitute(
            OperationId operationId, String userId, String operationType, String correlationId,
            OperationStatus status, OperationFailureType failureType, long version,
            Instant createdAt, Instant updatedAt, Instant startedAt, Instant terminalAt,
            int automaticRetryCount, int manualRetryCount, Instant lastRetryAt,
            String failureCode, Instant failureOccurredAt, boolean cancellationRequested,
            Instant cancellationRequestedAt, String cancellationRequestedBy, Instant expiresAt) {
        return new Operation(operationId, userId, operationType, correlationId, status,
                failureType, version, createdAt, updatedAt, startedAt, terminalAt,
                automaticRetryCount, manualRetryCount, lastRetryAt, failureCode,
                failureOccurredAt, cancellationRequested, cancellationRequestedAt,
                cancellationRequestedBy, expiresAt);
    }

    public OperationChange beginProcessing(Instant at) {
        requireStatus(OperationStatus.PENDING);
        if (cancellationRequested) throw new IllegalStateException("cancelled operation cannot start");
        Instant time = monotonic(at);
        Operation next = copy(OperationStatus.PROCESSING, null, nextVersion(), time,
                startedAt == null ? time : startedAt, null, automaticRetryCount,
                manualRetryCount, lastRetryAt, null, null, cancellationRequested,
                cancellationRequestedAt, cancellationRequestedBy, null);
        return change(next, status, OperationHistory.EventType.STARTED, time,
                "EXECUTION_STARTED", null, null, null);
    }

    public OperationChange retry(OperationRetryKind kind, Instant at) {
        Objects.requireNonNull(kind, "retry kind must not be null");
        Instant time = monotonic(at);
        if (status == OperationStatus.PARTIAL_SUCCESS) {
            if (kind != OperationRetryKind.AUTOMATIC) {
                throw new IllegalStateException("partial success can only resume automatically");
            }
        } else if (status == OperationStatus.FAILED && failureType == OperationFailureType.TEMPORARY) {
            // both retry kinds are permitted for temporary failures
        } else {
            throw new IllegalStateException("operation is not retryable");
        }
        if (kind == OperationRetryKind.AUTOMATIC && automaticRetryCount >= MAX_AUTOMATIC_RETRIES) {
            throw new IllegalStateException("automatic retry limit reached");
        }
        int automaticCount = automaticRetryCount + (kind == OperationRetryKind.AUTOMATIC ? 1 : 0);
        if (kind == OperationRetryKind.MANUAL && manualRetryCount == Integer.MAX_VALUE) {
            throw new IllegalStateException("manual retry counter overflow");
        }
        int manualCount = manualRetryCount + (kind == OperationRetryKind.MANUAL ? 1 : 0);
        Operation next = copy(OperationStatus.PROCESSING, null, nextVersion(), time,
                startedAt == null ? time : startedAt, null, automaticCount, manualCount,
                time, null, null, cancellationRequested, cancellationRequestedAt,
                cancellationRequestedBy, null);
        return change(next, status, OperationHistory.EventType.RETRIED, time,
                kind == OperationRetryKind.AUTOMATIC ? "AUTOMATIC_RETRY" : "MANUAL_RETRY",
                null, null, null);
    }

    public OperationChange succeed(Instant at, String reasonCode) {
        requireOneOf(OperationStatus.PROCESSING, OperationStatus.UNKNOWN);
        Instant time = monotonic(at);
        return terminalChange(OperationStatus.SUCCESS, null, time,
                OperationHistory.EventType.SUCCEEDED, reasonCode, null, null);
    }

    public OperationChange fail(OperationFailureType type, String code, Instant at, String reasonCode) {
        requireOneOf(OperationStatus.PROCESSING, OperationStatus.UNKNOWN);
        Objects.requireNonNull(type, "failureType must not be null");
        String failure = required(code, "failureCode");
        Instant time = monotonic(at);
        Operation next = copy(OperationStatus.FAILED, type, nextVersion(), time,
                startedAt, type == OperationFailureType.PERMANENT ? time : null,
                automaticRetryCount, manualRetryCount, lastRetryAt,
                failure, time, cancellationRequested, cancellationRequestedAt,
                cancellationRequestedBy,
                type == OperationFailureType.PERMANENT ? time.plus(TERMINAL_RETENTION) : null);
        return change(next, status, OperationHistory.EventType.FAILED, time,
                reasonCode, type, failure, null);
    }

    public OperationChange markPartialSuccess(Instant at, String reasonCode) {
        requireOneOf(OperationStatus.PROCESSING, OperationStatus.UNKNOWN);
        Instant time = monotonic(at);
        Operation next = copy(OperationStatus.PARTIAL_SUCCESS, null, nextVersion(), time,
                startedAt, null, automaticRetryCount, manualRetryCount, lastRetryAt,
                null, null, cancellationRequested, cancellationRequestedAt,
                cancellationRequestedBy, null);
        return change(next, status, OperationHistory.EventType.PARTIAL_SUCCESS, time,
                reasonCode, null, null, null);
    }

    public OperationChange markUnknown(Instant at, String reasonCode, String recoveryId) {
        requireStatus(OperationStatus.PROCESSING);
        Instant time = monotonic(at);
        Operation next = copy(OperationStatus.UNKNOWN, null, nextVersion(), time,
                startedAt, null, automaticRetryCount, manualRetryCount, lastRetryAt,
                null, null, cancellationRequested, cancellationRequestedAt,
                cancellationRequestedBy, null);
        return change(next, status, OperationHistory.EventType.UNKNOWN, time,
                reasonCode, null, null, recoveryId);
    }

    /** PENDING has no external work to stop, so request and cancellation complete atomically. */
    public OperationChange cancelPending(Instant at, String requestedBy) {
        requireStatus(OperationStatus.PENDING);
        String actor = required(requestedBy, "cancellationRequestedBy");
        Instant time = monotonic(at);
        Operation next = copy(OperationStatus.CANCELLED, null, nextVersion(), time,
                null, time, automaticRetryCount, manualRetryCount, lastRetryAt,
                null, null, true, time, actor, time.plus(TERMINAL_RETENTION));
        return change(next, status, OperationHistory.EventType.CANCELLED, time,
                "PENDING_CANCELLED", null, null, null);
    }

    /** Records an in-flight request; it does not claim that work has stopped. */
    public OperationChange requestCancellation(Instant at, String requestedBy, boolean recoveryInProgress) {
        requireStatus(OperationStatus.PROCESSING);
        if (recoveryInProgress) throw new IllegalStateException("cancellation is unavailable during recovery");
        if (cancellationRequested) throw new IllegalStateException("cancellation was already requested");
        String actor = required(requestedBy, "cancellationRequestedBy");
        Instant time = monotonic(at);
        Operation next = copy(status, failureType, nextVersion(), time, startedAt, terminalAt,
                automaticRetryCount, manualRetryCount, lastRetryAt, failureCode,
                failureOccurredAt, true, time, actor, expiresAt);
        return change(next, status, OperationHistory.EventType.CANCELLATION_REQUESTED, time,
                "CANCELLATION_REQUESTED", failureType, failureCode, null);
    }

    /** Converts an unconfirmed stop to UNKNOWN after the fixed grace period; never force-stops work. */
    public OperationChange markUnknownAfterCancellationTimeout(Instant at, String recoveryId) {
        requireStatus(OperationStatus.PROCESSING);
        if (!cancellationRequested) throw new IllegalStateException("cancellation was not requested");
        Instant time = monotonic(at);
        if (time.isBefore(cancellationRequestedAt.plus(CANCELLATION_STOP_TIMEOUT))) {
            throw new IllegalStateException("cancellation timeout has not elapsed");
        }
        return markUnknown(time, "CANCELLATION_STOP_TIMEOUT", recoveryId);
    }

    /** Completes cancellation only after safe-stop evidence; UNKNOWN additionally requires Recovery evidence. */
    public OperationChange confirmCancellation(
            Instant at, boolean safeStopConfirmed, boolean recoveryConfirmed, String recoveryId) {
        requireOneOf(OperationStatus.PROCESSING, OperationStatus.UNKNOWN);
        if (!cancellationRequested) throw new IllegalStateException("cancellation was not requested");
        if (!safeStopConfirmed) throw new IllegalStateException("safe stop is not confirmed");
        if (status == OperationStatus.UNKNOWN && !recoveryConfirmed) {
            throw new IllegalStateException("recovery must confirm the stop for UNKNOWN operations");
        }
        Instant time = monotonic(at);
        Operation next = copy(OperationStatus.CANCELLED, null, nextVersion(), time,
                startedAt, time, automaticRetryCount, manualRetryCount, lastRetryAt,
                null, null, cancellationRequested, cancellationRequestedAt,
                cancellationRequestedBy, time.plus(TERMINAL_RETENTION));
        return change(next, status, OperationHistory.EventType.CANCELLED, time,
                "SAFE_STOP_CONFIRMED", null, null, recoveryId);
    }

    private OperationChange terminalChange(
            OperationStatus terminalStatus, OperationFailureType type, Instant at,
            OperationHistory.EventType eventType, String reasonCode,
            String failureCode, String recoveryId) {
        Operation next = copy(terminalStatus, type, nextVersion(), at, startedAt, at,
                automaticRetryCount, manualRetryCount, lastRetryAt, failureCode,
                failureCode == null ? null : at, cancellationRequested,
                cancellationRequestedAt, cancellationRequestedBy, at.plus(TERMINAL_RETENTION));
        return change(next, status, eventType, at, reasonCode, type, failureCode, recoveryId);
    }

    private OperationChange change(
            Operation next, OperationStatus from, OperationHistory.EventType eventType,
            Instant at, String reasonCode, OperationFailureType type,
            String failureCode, String recoveryId) {
        return new OperationChange(next, OperationHistory.create(operationId, from,
                next.status, version, eventType, at, reasonCode, type,
                failureCode, correlationId, recoveryId));
    }

    private Operation copy(
            OperationStatus status, OperationFailureType failureType, long version,
            Instant updatedAt, Instant startedAt, Instant terminalAt,
            int automaticRetryCount, int manualRetryCount, Instant lastRetryAt,
            String failureCode, Instant failureOccurredAt, boolean cancellationRequested,
            Instant cancellationRequestedAt, String cancellationRequestedBy, Instant expiresAt) {
        return new Operation(operationId, userId, operationType, correlationId, status,
                failureType, version, createdAt, updatedAt, startedAt, terminalAt,
                automaticRetryCount, manualRetryCount, lastRetryAt, failureCode,
                failureOccurredAt, cancellationRequested, cancellationRequestedAt,
                cancellationRequestedBy, expiresAt);
    }

    private long nextVersion() {
        if (version == Long.MAX_VALUE) throw new IllegalStateException("operation version overflow");
        return version + 1;
    }

    private Instant monotonic(Instant at) {
        Objects.requireNonNull(at, "timestamp must not be null");
        if (at.isBefore(updatedAt)) throw new IllegalArgumentException("timestamp must not be before updatedAt");
        return at;
    }

    private void requireStatus(OperationStatus expected) {
        if (status != expected) throw new IllegalStateException("operation status must be " + expected);
    }

    private void requireOneOf(OperationStatus first, OperationStatus second) {
        if (status != first && status != second) {
            throw new IllegalStateException("operation status must be " + first + " or " + second);
        }
    }

    private void validateInvariants() {
        if (version < 1) throw new IllegalArgumentException("version must be >= 1");
        if (automaticRetryCount < 0 || automaticRetryCount > MAX_AUTOMATIC_RETRIES || manualRetryCount < 0) {
            throw new IllegalArgumentException("retry counters are out of range");
        }
        if (updatedAt.isBefore(createdAt) || (startedAt != null && startedAt.isBefore(createdAt))) {
            throw new IllegalArgumentException("operation timestamps are inconsistent");
        }
        if (status != OperationStatus.PENDING && status != OperationStatus.CANCELLED && startedAt == null) {
            throw new IllegalArgumentException("startedAt is required after execution begins");
        }
        if ((status == OperationStatus.FAILED) != (failureType != null)) {
            throw new IllegalArgumentException("failureType must exist exactly when status is FAILED");
        }
        boolean terminal = status.isTerminal(failureType);
        if (terminal != (terminalAt != null && expiresAt != null)) {
            throw new IllegalArgumentException("terminalAt and expiresAt must match terminal status");
        }
        if (!terminal && (terminalAt != null || expiresAt != null)) {
            throw new IllegalArgumentException("non-terminal operation cannot have terminal timestamps");
        }
        if (terminal && (!expiresAt.equals(terminalAt.plus(TERMINAL_RETENTION))
                || updatedAt.isBefore(terminalAt))) {
            throw new IllegalArgumentException("terminal retention timestamps are inconsistent");
        }
        if ((failureCode == null) != (failureOccurredAt == null)
                || (failureCode != null && status != OperationStatus.FAILED)) {
            throw new IllegalArgumentException("failure details must belong to FAILED status");
        }
        if (lastRetryAt != null && (lastRetryAt.isBefore(createdAt) || lastRetryAt.isAfter(updatedAt))) {
            throw new IllegalArgumentException("lastRetryAt is outside the operation lifetime");
        }
        if (failureOccurredAt != null && (failureOccurredAt.isBefore(createdAt)
                || failureOccurredAt.isAfter(updatedAt))) {
            throw new IllegalArgumentException("failureOccurredAt is outside the operation lifetime");
        }
        if (cancellationRequestedAt != null && (cancellationRequestedAt.isBefore(createdAt)
                || cancellationRequestedAt.isAfter(updatedAt))) {
            throw new IllegalArgumentException("cancellationRequestedAt is outside the operation lifetime");
        }
        if (cancellationRequested != (cancellationRequestedAt != null && cancellationRequestedBy != null)) {
            throw new IllegalArgumentException("cancellation request attributes are inconsistent");
        }
        if (lastRetryAt == null != (automaticRetryCount == 0 && manualRetryCount == 0)) {
            throw new IllegalArgumentException("lastRetryAt must match retry counters");
        }
        if (automaticRetryCount > 0 && lastRetryAt == null) {
            throw new IllegalArgumentException("automatic retries require lastRetryAt");
        }
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name + " must not be null");
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

    public OperationId operationId() { return operationId; }
    public String userId() { return userId; }
    public String operationType() { return operationType; }
    public String correlationId() { return correlationId; }
    public OperationStatus status() { return status; }
    public OperationFailureType failureType() { return failureType; }
    public long version() { return version; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }
    public Instant startedAt() { return startedAt; }
    public Instant terminalAt() { return terminalAt; }
    public int automaticRetryCount() { return automaticRetryCount; }
    public int manualRetryCount() { return manualRetryCount; }
    public Instant lastRetryAt() { return lastRetryAt; }
    public String failureCode() { return failureCode; }
    public Instant failureOccurredAt() { return failureOccurredAt; }
    public boolean cancellationRequested() { return cancellationRequested; }
    public Instant cancellationRequestedAt() { return cancellationRequestedAt; }
    public String cancellationRequestedBy() { return cancellationRequestedBy; }
    public Instant expiresAt() { return expiresAt; }
}
