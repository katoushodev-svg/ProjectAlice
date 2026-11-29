package com.projectalice.backend.operation.domain;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Stable, content-free identity of an operation. */
public record OperationId(String value) {

    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

    public OperationId {
        Objects.requireNonNull(value, "operationId must not be null");
        if (!CANONICAL_UUID.matcher(value).matches()) {
            throw new IllegalArgumentException("operationId must be a canonical lowercase UUID");
        }
    }

    public static OperationId generate() {
        return new OperationId(UUID.randomUUID().toString());
    }
}
