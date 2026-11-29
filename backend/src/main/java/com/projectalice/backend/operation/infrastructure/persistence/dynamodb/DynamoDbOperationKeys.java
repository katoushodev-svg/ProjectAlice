package com.projectalice.backend.operation.infrastructure.persistence.dynamodb;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

final class DynamoDbOperationKeys {
    private static final DateTimeFormatter UTC_FIXED =
            DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private DynamoDbOperationKeys() {}

    static String encodedUserId(String userId) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(userId.getBytes(StandardCharsets.UTF_8));
    }

    static String operationPk(String userId, String operationId) {
        return "MEMORY_OPERATION#USER#" + encodedUserId(userId) + "#" + operationId;
    }

    static Map<String, AttributeValue> operationKey(String userId, String operationId) {
        return Map.of("pk", s(operationPk(userId, operationId)), "sk", s("META"));
    }

    static Map<String, AttributeValue> historyKey(String userId, String operationId,
                                                   Instant occurredAt, String eventId) {
        return Map.of("pk", s(operationPk(userId, operationId)),
                "sk", s("HISTORY#" + utc(occurredAt) + "#" + eventId));
    }

    static Map<String, AttributeValue> lockKey(String userId) {
        return Map.of("pk", s("MEMORY_OPERATION#LOCK#" + encodedUserId(userId)), "sk", s("STATE"));
    }

    static Map<String, AttributeValue> bindingKey(String userId, String keyHash) {
        return Map.of("pk", s("MEMORY_OPERATION#IDEMPOTENCY#USER#" + encodedUserId(userId) + "#" + keyHash),
                "sk", s("KEY"));
    }

    static Map<String, AttributeValue> pendingKey(String userId, String operationId, Instant createdAt) {
        int shard = shard(operationId);
        return Map.of("pk", s("MEMORY_OPERATION#PENDING#SHARD#" + "%02d".formatted(shard)),
                "sk", s(utc(createdAt) + "#USER#" + encodedUserId(userId) + "#OP#" + operationId));
    }

    static Map<String, AttributeValue> executionKey(String userId, String operationId,
                                                     long sourceVersion, String eventId) {
        return Map.of("pk", s(operationPk(userId, operationId)),
                "sk", s("EXECUTION#" + "%020d".formatted(sourceVersion) + "#" + eventId));
    }

    static Map<String, AttributeValue> queueKey(String operationId, String eventId, Instant dueAt) {
        int shard = shard(operationId);
        return Map.of("pk", s("MEMORY_OPERATION#EXECUTION#SHARD#" + "%02d".formatted(shard)),
                "sk", s("READY#" + dueAt.toEpochMilli() + "#" + eventId));
    }

    static Map<String, AttributeValue> workerKey(String userId, String operationId, String eventId) {
        return Map.of("pk", s(operationPk(userId, operationId)), "sk", s("WORKER#" + eventId));
    }

    static int shard(String operationId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(operationId.getBytes(StandardCharsets.UTF_8));
            return (digest[digest.length - 1] & 0xff) % 8;
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    static String keyHash(String rawKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    static String utc(Instant instant) { return UTC_FIXED.format(instant); }
    static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    static AttributeValue n(long value) { return AttributeValue.builder().n(Long.toString(value)).build(); }
}
