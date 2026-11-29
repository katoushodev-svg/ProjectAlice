package com.projectalice.backend.operation.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Append-only lifecycle evidence; deliberately distinct from Audit Event. */
public record OperationHistory(
        String eventId,
        OperationId operationId,
        OperationStatus fromStatus,
        OperationStatus toStatus,
        long fromVersion,
        long toVersion,
        EventType eventType,
        Instant occurredAt,
        String reasonCode,
        OperationFailureType failureType,
        String failureCode,
        String correlationId,
        String recoveryId) {

    public OperationHistory {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(operationId, "operationId must not be null");
        Objects.requireNonNull(toStatus, "toStatus must not be null");
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        if (fromVersion < 0 || toVersion < 1 || toVersion != fromVersion + 1) {
            throw new IllegalArgumentException("history versions must be consecutive and positive");
        }
        if (fromStatus == null && fromVersion != 0) {
            throw new IllegalArgumentException("creation history must start at version zero");
        }
        if (fromStatus != null && fromVersion == 0) {
            throw new IllegalArgumentException("non-creation history must have a positive source version");
        }
        if (eventType == EventType.FAILED && failureType == null) {
            throw new IllegalArgumentException("failureType is required for failure history");
        }
    }

    static OperationHistory create(
            OperationId operationId,
            OperationStatus fromStatus,
            OperationStatus toStatus,
            long fromVersion,
            EventType eventType,
            Instant at,
            String reasonCode,
            OperationFailureType failureType,
            String failureCode,
            String correlationId,
            String recoveryId) {
        return new OperationHistory(UUID.randomUUID().toString(), operationId, fromStatus, toStatus,
                fromVersion, fromVersion + 1, eventType, at, reasonCode, failureType,
                failureCode, correlationId, recoveryId);
    }

    public enum EventType {
        CREATED,
        STARTED,
        RETRIED,
        SUCCEEDED,
        FAILED,
        PARTIAL_SUCCESS,
        UNKNOWN,
        CANCELLATION_REQUESTED,
        CANCELLED
    }
}
