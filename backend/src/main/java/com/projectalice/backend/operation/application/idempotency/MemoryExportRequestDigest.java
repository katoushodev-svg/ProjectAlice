package com.projectalice.backend.operation.application.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import org.erdtman.jcs.JsonCanonicalizer;

/** R-02 MEMORY_EXPORT Schema v1 projection and Request Digest Version 1. */
public final class MemoryExportRequestDigest {
    public static final int REQUEST_SCHEMA_VERSION = 1;
    public static final int DIGEST_VERSION = 1;
    public static final String OPERATION_TYPE = "MEMORY_EXPORT";
    private static final int MAX_CANONICAL_BYTES = 64 * 1024;
    private static final byte[] DOMAIN = "ALICE_GENERIC_OPERATION_REQUEST_V1".getBytes(StandardCharsets.UTF_8);
    private static final ObjectMapper JSON = new ObjectMapper();
    private final GenericOperationDigestSecretProvider secrets;

    public MemoryExportRequestDigest(GenericOperationDigestSecretProvider secrets) {
        this.secrets = Objects.requireNonNull(secrets, "secrets must not be null");
    }

    public Result digest(Map<String, Object> body) {
        String passphrase = validate(body);
        try { return digestValidated(passphrase, secrets.activeVersion()); }
        catch (RuntimeException unavailable) { throw new DigestUnavailableException(); }
    }

    public Result digestForVersion(Map<String, Object> body, String secretVersion) {
        String passphrase = validate(body);
        try { return digestValidated(passphrase, Objects.requireNonNull(secretVersion)); }
        catch (RuntimeException unavailable) { throw new DigestUnavailableException(); }
    }

    private Result digestValidated(String passphrase, String secretVersion) {
        try {
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("passphrase", passphrase);
            Map<String, Object> projection = new LinkedHashMap<>();
            projection.put("operationType", OPERATION_TYPE);
            projection.put("request", request);
            byte[] canonical = new JsonCanonicalizer(JSON.writeValueAsString(projection))
                    .getEncodedString().getBytes(StandardCharsets.UTF_8);
            if (canonical.length > MAX_CANONICAL_BYTES) throw new RequestTooLargeException();
            byte[] message = ByteBuffer.allocate(4 + DOMAIN.length + 4 + canonical.length)
                    .order(ByteOrder.BIG_ENDIAN).putInt(DOMAIN.length).put(DOMAIN)
                    .putInt(canonical.length).put(canonical).array();
            SecretKey key = secrets.secretFor(secretVersion);
            if (key == null || !"HmacSHA256".equalsIgnoreCase(key.getAlgorithm()))
                throw new DigestUnavailableException();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return new Result(HexFormat.of().formatHex(mac.doFinal(message)), REQUEST_SCHEMA_VERSION,
                    DIGEST_VERSION, secretVersion);
        } catch (RequestTooLargeException | InvalidExportRequestException | DigestUnavailableException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new DigestUnavailableException();
        }
    }

    public static boolean matches(String expectedHex, String actualHex) {
        if (expectedHex == null || actualHex == null) return false;
        try {
            byte[] expected = HexFormat.of().parseHex(expectedHex);
            byte[] actual = HexFormat.of().parseHex(actualHex);
            return expected.length == 32 && actual.length == 32 && MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException malformed) { return false; }
    }

    private static String validate(Map<String, Object> body) {
        if (body == null || body.size() != 1 || !body.containsKey("passphrase"))
            throw new InvalidExportRequestException();
        Object value = body.get("passphrase");
        if (!(value instanceof String passphrase)) throw new InvalidExportRequestException();
        int codePoints = passphrase.codePointCount(0, passphrase.length());
        int utf8Bytes = passphrase.getBytes(StandardCharsets.UTF_8).length;
        if (codePoints < 12 || codePoints > 128 || utf8Bytes > 512
                || passphrase.isBlank()) throw new InvalidExportRequestException();
        return passphrase;
    }

    public record Result(String digest, int requestSchemaVersion, int digestVersion, String secretVersion) {}
    public static final class InvalidExportRequestException extends RuntimeException {
        public InvalidExportRequestException() { super("Invalid memory export request"); }
    }
    public static final class RequestTooLargeException extends RuntimeException {
        public RequestTooLargeException() { super("Canonical request exceeds the configured limit"); }
    }
    public static final class DigestUnavailableException extends RuntimeException {
        public DigestUnavailableException() { super("Idempotency digest is unavailable"); }
    }
}
