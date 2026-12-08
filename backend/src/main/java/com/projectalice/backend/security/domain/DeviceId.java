package com.projectalice.backend.security.domain;

import java.util.UUID;

public record DeviceId(String value) {
    public DeviceId {
        if (value == null || !UUID.fromString(value).toString().equals(value)) {
            throw new IllegalArgumentException("Canonical Device ID required");
        }
    }

    public static DeviceId generate() { return new DeviceId(UUID.randomUUID().toString()); }
}
