package com.projectalice.backend.security.domain;

public record DeviceCredentialVersion(int value) {
    public DeviceCredentialVersion {
        if (value < 1) throw new IllegalArgumentException("Credential Version must be positive");
    }

    public DeviceCredentialVersion next() { return new DeviceCredentialVersion(Math.addExact(value, 1)); }
}
