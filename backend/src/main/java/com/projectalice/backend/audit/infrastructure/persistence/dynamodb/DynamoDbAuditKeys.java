package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import com.projectalice.backend.audit.domain.AuditScope;

public final class DynamoDbAuditKeys {
    private static final DateTimeFormatter UTC_FIXED =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private DynamoDbAuditKeys() {}

    public static String encodedUserId(String userId) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(userId.getBytes(StandardCharsets.UTF_8));
    }

    public static Map<String, AttributeValue> sequenceKey(String userId) {
        return Map.of("pk", s("USER#" + encodedUserId(userId) + "#AUDIT#SEQUENCE"), "sk", s("COUNTER"));
    }
    public static Map<String, AttributeValue> sequenceKey(AuditScope scope, String userId) {
        return scope == AuditScope.USER ? sequenceKey(userId)
                : Map.of("pk", s("SYSTEM#SECURITY#AUDIT#SEQUENCE"), "sk", s("COUNTER"));
    }

    public static Map<String, AttributeValue> outboxKey(String userId, long sequence, String eventId) {
        return outboxKey(AuditScope.USER, userId, sequence, eventId);
    }
    public static Map<String, AttributeValue> outboxKey(AuditScope scope, String userId, long sequence, String eventId) {
        int shard = outboxShard(eventId);
        return Map.of("pk", s("OUTBOX#AUDIT#SHARD#" + "%02d".formatted(shard)),
                "sk", s((scope == AuditScope.USER ? "USER#" + encodedUserId(userId) : "SYSTEM")
                        + "#SEQ#" + "%020d".formatted(sequence) + "#" + eventId));
    }

    public static Map<String, AttributeValue> cursorKey(String userId) {
        return Map.of("pk", s("USER#" + encodedUserId(userId) + "#AUDIT#DELIVERY"), "sk", s("CURSOR"));
    }
    public static Map<String, AttributeValue> cursorKey(AuditScope scope, String userId) {
        return scope == AuditScope.USER ? cursorKey(userId)
                : Map.of("pk", s("SYSTEM#SECURITY#AUDIT#DELIVERY"), "sk", s("CURSOR"));
    }

    public static Map<String, AttributeValue> eventKey(String userId, Instant timestamp, String eventId) {
        String month = DateTimeFormatter.ofPattern("yyyyMM").withZone(ZoneOffset.UTC).format(timestamp);
        return Map.of("pk", s("USER#" + userId + "#AUDIT#" + month),
                "sk", s(UTC_FIXED.format(timestamp) + "#" + eventId));
    }
    public static Map<String, AttributeValue> eventKey(AuditScope scope, String userId, Instant timestamp, String eventId) {
        if (scope == AuditScope.USER) return eventKey(userId, timestamp, eventId);
        return Map.of("pk", s("SYSTEM#SECURITY#AUDIT#EVENT#" + eventId), "sk", s("EVENT"));
    }

    public static int outboxShard(String eventId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(eventId.getBytes(StandardCharsets.UTF_8));
            return (digest[digest.length - 1] & 0xff) % 8;
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public static String utc(Instant instant) { return UTC_FIXED.format(instant); }

    public static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    public static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
}
