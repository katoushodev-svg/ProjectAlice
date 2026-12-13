package com.projectalice.backend.audit.application;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditEventType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.erdtman.jcs.JsonCanonicalizer;

/** Canonical projection, payload validation, and SHA-256 verification for Audit Hash V1. */
public final class AuditEventHashV1 {
    public static final String VERSION = "JCS_SHA256_V1";

    private static final Set<String> PAYLOAD_V1_FIELDS = Set.of("operationId", "correlationId");
    private static final JsonFactory JSON_FACTORY = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();
    private static final ObjectMapper JSON = new ObjectMapper(JSON_FACTORY);
    private static final DateTimeFormatter TIMESTAMP = new DateTimeFormatterBuilder()
            .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
            .appendFraction(ChronoField.NANO_OF_SECOND, 9, 9, true)
            .appendLiteral('Z')
            .toFormatter(Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    private AuditEventHashV1() {}

    public enum Verification { VALID, MISMATCH, UNSUPPORTED_VERSION, INVALID_EVENT, VERIFICATION_ERROR }

    /** Generates the V1 digest and returns an immutable Event carrying its paired metadata. */
    public static AuditEvent withHash(AuditEvent event) {
        Objects.requireNonNull(event, "event must not be null");
        if (event.eventHash() != null || event.hashVersion() != null) {
            throw new IllegalArgumentException("Hash V1 generation requires an unhashed event");
        }
        String hash = sha256(canonicalJson(event));
        return new AuditEvent(event.eventId(), event.userId(), event.sequence(), event.eventType(),
                event.severity(), event.actorType(), event.actorId(), event.targetType(), event.targetId(),
                event.operationId(), event.recoveryId(), event.correlationId(), event.timestamp(),
                event.schemaVersion(), event.payload(), hash, VERSION);
    }

    public static Verification verify(AuditEvent event) {
        if (event == null) return Verification.INVALID_EVENT;
        if (event.hashVersion() != null && !VERSION.equals(event.hashVersion())) {
            return Verification.UNSUPPORTED_VERSION;
        }
        if (event.eventHash() == null && event.hashVersion() == null) {
            return Verification.VERIFICATION_ERROR;
        }
        if (event.eventHash() == null || event.hashVersion() == null) {
            return Verification.INVALID_EVENT;
        }
        if (!event.eventHash().matches("[0-9a-f]{64}")) return Verification.INVALID_EVENT;
        final String expected;
        try {
            expected = sha256(canonicalJson(event));
        } catch (InvalidAuditEventException | CanonicalizationFailure exception) {
            return Verification.INVALID_EVENT;
        } catch (RuntimeException exception) {
            return Verification.VERIFICATION_ERROR;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                event.eventHash().getBytes(StandardCharsets.US_ASCII))
                ? Verification.VALID : Verification.MISMATCH;
    }

    /** Returns the canonical UTF-8 JSON text for the fixed 15-member Event projection. */
    public static String canonicalJson(AuditEvent event) {
        validateRequiredEventFields(event);
        JsonNode payload = validatedPayload(event);
        ObjectNode projection = JSON.createObjectNode();
        projection.put("eventId", event.eventId());
        projection.put("userId", event.userId());
        projection.put("sequence", Long.toString(event.sequence()));
        projection.put("eventType", event.eventType());
        nullable(projection, "severity", event.severity());
        nullable(projection, "actorType", event.actorType());
        nullable(projection, "actorId", event.actorId());
        nullable(projection, "targetType", event.targetType());
        nullable(projection, "targetId", event.targetId());
        nullable(projection, "operationId", event.operationId());
        nullable(projection, "recoveryId", event.recoveryId());
        nullable(projection, "correlationId", event.correlationId());
        projection.put("timestamp", TIMESTAMP.format(event.timestamp()));
        projection.put("schemaVersion", event.schemaVersion());
        projection.set("payload", payload);
        try {
            return new JsonCanonicalizer(JSON.writeValueAsString(projection)).getEncodedString();
        } catch (IOException | RuntimeException exception) {
            throw new CanonicalizationFailure(exception);
        }
    }

    /** Creates the current factory's Payload without hand-built JSON or unsafe escaping. */
    public static String payloadV1(String operationId, String correlationId) {
        if (operationId == null || operationId.isBlank() || correlationId == null || correlationId.isBlank()) {
            throw new IllegalArgumentException("Payload v1 identifiers must be non-blank strings");
        }
        ObjectNode payload = JSON.createObjectNode();
        payload.put("operationId", operationId);
        payload.put("correlationId", correlationId);
        try {
            return JSON.writeValueAsString(payload);
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to serialize Audit Payload v1", exception);
        }
    }

    private static void validateRequiredEventFields(AuditEvent event) {
        if (event == null || event.eventId() == null || event.eventId().isBlank()
                || event.userId() == null || event.userId().isBlank()
                || event.eventType() == null || event.eventType().isBlank()
                || event.sequence() < 1 || event.timestamp() == null || event.schemaVersion() != 1) {
            throw new InvalidAuditEventException();
        }
        try {
            AuditEventType.fromValue(event.eventType());
        } catch (RuntimeException exception) {
            throw new InvalidAuditEventException();
        }
    }

    private static JsonNode validatedPayload(AuditEvent event) {
        if (event.payload() == null) throw new InvalidAuditEventException();
        try (JsonParser parser = JSON_FACTORY.createParser(event.payload())) {
            JsonNode payload = JSON.readTree(parser);
            if (payload == null || !payload.isObject() || parser.nextToken() != null
                    || payload.size() != PAYLOAD_V1_FIELDS.size()) {
                throw new InvalidAuditEventException();
            }
            Set<String> names = new java.util.HashSet<>();
            payload.fieldNames().forEachRemaining(names::add);
            if (!names.equals(PAYLOAD_V1_FIELDS)) throw new InvalidAuditEventException();
            JsonNode operationId = payload.get("operationId");
            JsonNode correlationId = payload.get("correlationId");
            if (operationId == null || !operationId.isTextual() || operationId.textValue().isBlank()
                    || correlationId == null || !correlationId.isTextual() || correlationId.textValue().isBlank()
                    || !Objects.equals(operationId.textValue(), event.operationId())
                    || !Objects.equals(correlationId.textValue(), event.correlationId())) {
                throw new InvalidAuditEventException();
            }
            return payload;
        } catch (InvalidAuditEventException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new InvalidAuditEventException();
        }
    }

    private static void nullable(ObjectNode object, String name, String value) {
        if (value == null) object.putNull(name);
        else object.put(name, value);
    }

    private static String sha256(String canonicalJson) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonicalJson.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static final class InvalidAuditEventException extends RuntimeException {}
    private static final class CanonicalizationFailure extends RuntimeException {
        private CanonicalizationFailure(Throwable cause) { super(cause); }
    }
}
