package com.projectalice.backend.operation.domain;

public enum OperationStatus {
    PENDING,
    PROCESSING,
    UNKNOWN,
    PARTIAL_SUCCESS,
    FAILED,
    SUCCESS,
    CANCELLED;

    public boolean isTerminal(OperationFailureType failureType) {
        return this == SUCCESS || this == CANCELLED
                || (this == FAILED && failureType == OperationFailureType.PERMANENT);
    }
}
