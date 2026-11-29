package com.projectalice.backend.audit.infrastructure;

import java.util.Objects;

/** Physical table names for the two Audit persistence boundaries. */
public record AuditTableNames(String eventTableName, String coordinationTableName) {
    public AuditTableNames {
        Objects.requireNonNull(eventTableName, "eventTableName must not be null");
        Objects.requireNonNull(coordinationTableName, "coordinationTableName must not be null");
        if (eventTableName.isBlank()) throw new IllegalArgumentException("eventTableName must not be blank");
        if (coordinationTableName.isBlank()) throw new IllegalArgumentException("coordinationTableName must not be blank");
    }
}
