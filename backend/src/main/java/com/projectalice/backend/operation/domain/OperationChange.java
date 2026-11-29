package com.projectalice.backend.operation.domain;

import java.util.Objects;

/** A new aggregate snapshot and the append-only history item that records the same change. */
public record OperationChange(Operation operation, OperationHistory history) {
    public OperationChange {
        Objects.requireNonNull(operation, "operation must not be null");
        Objects.requireNonNull(history, "history must not be null");
        if (!operation.operationId().equals(history.operationId())
                || operation.version() != history.toVersion()
                || operation.status() != history.toStatus()) {
            throw new IllegalArgumentException("history must describe the resulting operation");
        }
    }
}
