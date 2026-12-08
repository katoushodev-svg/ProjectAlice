package com.projectalice.backend.security.domain;

import java.text.Normalizer;
import java.time.Instant;
import java.util.Objects;

/** Public metadata for a registered device. Token digests are deliberately not part of this type. */
public record AllowedDeviceCredential(DeviceId deviceId, String displayName, Status status,
        DeviceCredentialVersion credentialVersion, Instant createdAt, Instant rotatedAt, Instant revokedAt) {
    public AllowedDeviceCredential {
        Objects.requireNonNull(deviceId, "deviceId must not be null");
        displayName = normalizeDisplayName(displayName);
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(credentialVersion, "credentialVersion must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
        if (status == Status.ACTIVE && revokedAt != null) throw new IllegalArgumentException("Active device cannot be revoked");
        if (status == Status.REVOKED && revokedAt == null) throw new IllegalArgumentException("Revoked device requires revokedAt");
    }

    public enum Status { ACTIVE, REVOKED }

    public static String normalizeDisplayName(String value) {
        if (value == null) throw new IllegalArgumentException("Device display name is required");
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC);
        int scalars = normalized.codePointCount(0, normalized.length());
        if (scalars < 1 || scalars > 80 || normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256
                || normalized.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid device display name");
        }
        return normalized;
    }
}
