package com.projectalice.backend.security.domain;

import java.util.Objects;

/** Contains the one-time token returned by Issue or Rotate. Never log this value. */
public final class IssuedAllowedDeviceCredential {
    private final AllowedDeviceCredential device;
    private final String token;

    public IssuedAllowedDeviceCredential(AllowedDeviceCredential device, String token) {
        this.device = Objects.requireNonNull(device, "device must not be null");
        if (token == null || token.isBlank()) throw new IllegalArgumentException("token is required");
        this.token = token;
    }

    public AllowedDeviceCredential device() { return device; }
    public String token() { return token; }

    @Override public String toString() {
        return "IssuedAllowedDeviceCredential[deviceId=" + device.deviceId().value() + ", token=[REDACTED]]";
    }
}
