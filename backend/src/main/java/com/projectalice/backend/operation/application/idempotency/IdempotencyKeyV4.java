package com.projectalice.backend.operation.application.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/** Strict R-02 UUID v4 parsing and deterministic SHA-256 key hashing. */
public record IdempotencyKeyV4(String canonicalValue, byte[] hash) {
    private static final Pattern UUID_V4 = Pattern.compile(
            "(?i)^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

    public IdempotencyKeyV4 {
        if (canonicalValue == null || hash == null || hash.length != 32)
            throw new IllegalArgumentException("invalid idempotency key");
        hash = hash.clone();
    }

    public static IdempotencyKeyV4 parse(String raw) {
        if (raw == null || !UUID_V4.matcher(raw).matches()) throw new InvalidKeyException();
        try {
            String canonical = UUID.fromString(raw).toString();
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return new IdempotencyKeyV4(canonical, digest);
        } catch (IllegalArgumentException | NoSuchAlgorithmException invalid) {
            throw new InvalidKeyException();
        }
    }

    @Override public byte[] hash() { return hash.clone(); }
    public String lowercaseHexHash() { return HexFormat.of().formatHex(hash); }

    public static final class InvalidKeyException extends RuntimeException {
        public InvalidKeyException() { super("Idempotency-Key must be a UUID v4"); }
    }
}
