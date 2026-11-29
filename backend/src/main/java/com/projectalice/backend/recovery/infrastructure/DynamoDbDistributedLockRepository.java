package com.projectalice.backend.recovery.infrastructure;

import com.projectalice.backend.recovery.application.port.out.DistributedLockRepository;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

/** DynamoDB implementation using the existing Memory Table and operation namespace. */
public final class DynamoDbDistributedLockRepository implements DistributedLockRepository {
    private static final String ITEM_TYPE = "USER_DISTRIBUTED_LOCK";
    private static final String SORT_KEY = "STATE";
    private static final String ONE = "1";
    private static final java.time.Duration LEASE = java.time.Duration.ofSeconds(60);

    private final DynamoDbClient client;
    private final String tableName;

    public DynamoDbDistributedLockRepository(DynamoDbClient client, String tableName) {
        this.client = Objects.requireNonNull(client, "client must not be null");
        this.tableName = Objects.requireNonNull(tableName, "tableName must not be null");
        if (tableName.isBlank()) throw new IllegalArgumentException("tableName must not be blank");
    }

    @Override
    public boolean requestRecoveryPriority(String userId, String ownerId, Instant pendingUntil, Instant now) {
        validateOwnerId(ownerId);
        if (!pendingUntil.isAfter(now)) throw new IllegalArgumentException("pendingUntil must be in the future");
        var request = UpdateItemRequest.builder()
                .tableName(tableName)
                .key(key(userId))
                .updateExpression("SET #itemType = :itemType, #pendingOwner = :owner, #pendingUntil = :until")
                .conditionExpression("(attribute_not_exists(#pendingOwner) OR #pendingUntil <= :now OR #pendingOwner = :owner) "
                        + "AND (attribute_not_exists(#itemType) OR #itemType = :itemType)")
                .expressionAttributeNames(Map.of(
                        "#itemType", "itemType",
                        "#pendingOwner", "recoveryPendingOwnerId",
                        "#pendingUntil", "recoveryPendingUntilEpochMillis"))
                .expressionAttributeValues(Map.of(
                        ":itemType", s(ITEM_TYPE),
                        ":owner", s(ownerId),
                        ":until", n(pendingUntil.toEpochMilli()),
                        ":now", n(now.toEpochMilli())))
                .build();
        try {
            client.updateItem(request);
            return true;
        } catch (ConditionalCheckFailedException occupiedByAnotherRecovery) {
            return false;
        }
    }

    @Override
    public void cancelRecoveryPriority(String userId, String ownerId) {
        validateOwnerId(ownerId);
        var request = UpdateItemRequest.builder()
                .tableName(tableName)
                .key(key(userId))
                .updateExpression("REMOVE #pendingOwner, #pendingUntil")
                .conditionExpression("#pendingOwner = :owner")
                .expressionAttributeNames(Map.of(
                        "#pendingOwner", "recoveryPendingOwnerId",
                        "#pendingUntil", "recoveryPendingUntilEpochMillis"))
                .expressionAttributeValues(Map.of(":owner", s(ownerId)))
                .build();
        try {
            client.updateItem(request);
        } catch (ConditionalCheckFailedException alreadyClearedOrReplaced) {
            // Cancellation is idempotent and fenced to this Recovery request.
        }
    }

    @Override
    public Optional<DistributedLockLease> tryAcquire(
            String userId, String ownerId, DistributedLockLease.Priority priority, Instant now) {
        Objects.requireNonNull(priority, "priority must not be null");
        validateOwnerId(ownerId);
        String condition = "(attribute_not_exists(#itemType) OR #itemType = :itemType) "
                + "AND (attribute_not_exists(#owner) OR #lease <= :now) AND "
                + (priority == DistributedLockLease.Priority.RECOVERY
                ? "#pendingOwner = :owner AND #pendingUntil > :now"
                : "(attribute_not_exists(#pendingOwner) OR #pendingUntil <= :now)");

        var request = UpdateItemRequest.builder()
                .tableName(tableName)
                .key(key(userId))
                .updateExpression("SET #itemType = :itemType, #owner = :owner, #ownerType = :ownerType, #lease = :lease "
                        + "REMOVE #pendingOwner, #pendingUntil ADD #fence :one")
                .conditionExpression(condition)
                .expressionAttributeNames(Map.of(
                        "#itemType", "itemType",
                        "#owner", "ownerId",
                        "#ownerType", "ownerType",
                        "#lease", "leaseExpiresAtEpochMillis",
                        "#pendingOwner", "recoveryPendingOwnerId",
                        "#pendingUntil", "recoveryPendingUntilEpochMillis",
                        "#fence", "fencingToken"))
                .expressionAttributeValues(Map.of(
                        ":itemType", s(ITEM_TYPE),
                        ":owner", s(ownerId),
                        ":ownerType", s(priority.name()),
                        ":lease", n(now.plus(LEASE).toEpochMilli()),
                        ":now", n(now.toEpochMilli()),
                        ":one", n(ONE)))
                .returnValues(ReturnValue.ALL_NEW)
                .build();
        try {
            Map<String, AttributeValue> item = client.updateItem(request).attributes();
            return Optional.of(toLease(userId, item));
        } catch (ConditionalCheckFailedException contention) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<DistributedLockLease> renew(DistributedLockLease lease, Instant now) {
        var request = UpdateItemRequest.builder()
                .tableName(tableName)
                .key(key(lease.userId()))
                .updateExpression("SET #lease = :lease")
                .conditionExpression("#owner = :owner AND #fence = :fence AND #lease > :now")
                .expressionAttributeNames(Map.of(
                        "#owner", "ownerId", "#fence", "fencingToken", "#lease", "leaseExpiresAtEpochMillis"))
                .expressionAttributeValues(Map.of(
                        ":owner", s(lease.ownerId()),
                        ":fence", n(lease.fencingToken().toString()),
                        ":lease", n(now.plus(LEASE).toEpochMilli()),
                        ":now", n(now.toEpochMilli())))
                .returnValues(ReturnValue.ALL_NEW)
                .build();
        try {
            return Optional.of(toLease(lease.userId(), client.updateItem(request).attributes()));
        } catch (ConditionalCheckFailedException lostOwnership) {
            return Optional.empty();
        }
    }

    @Override
    public boolean release(DistributedLockLease lease) {
        var request = UpdateItemRequest.builder()
                .tableName(tableName)
                .key(key(lease.userId()))
                .updateExpression("REMOVE #owner, #ownerType, #lease")
                .conditionExpression("#owner = :owner AND #fence = :fence")
                .expressionAttributeNames(Map.of(
                        "#owner", "ownerId", "#ownerType", "ownerType", "#lease", "leaseExpiresAtEpochMillis",
                        "#fence", "fencingToken"))
                .expressionAttributeValues(Map.of(
                        ":owner", s(lease.ownerId()), ":fence", n(lease.fencingToken().toString())))
                .build();
        try {
            client.updateItem(request);
            return true;
        } catch (ConditionalCheckFailedException notCurrentOwner) {
            return false;
        }
    }

    @Override
    public boolean isCurrentOwner(DistributedLockLease lease, Instant now) {
        Map<String, AttributeValue> item = client.getItem(GetItemRequest.builder()
                .tableName(tableName).key(key(lease.userId())).consistentRead(true).build()).item();
        if (item == null || !lease.ownerId().equals(nullableString(item, "ownerId"))) return false;
        return lease.fencingToken().equals(readBigInteger(item, "fencingToken"))
                && readLong(item, "leaseExpiresAtEpochMillis") > now.toEpochMilli();
    }

    private static DistributedLockLease toLease(String userId, Map<String, AttributeValue> item) {
        return new DistributedLockLease(userId, readString(item, "ownerId"), readBigInteger(item, "fencingToken"),
                Instant.ofEpochMilli(readLong(item, "leaseExpiresAtEpochMillis")),
                DistributedLockLease.Priority.valueOf(readString(item, "ownerType")));
    }

    private static Map<String, AttributeValue> key(String userId) {
        Objects.requireNonNull(userId, "userId must not be null");
        byte[] bytes = userId.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > 256) throw new IllegalArgumentException("userId must contain 1 to 256 UTF-8 bytes");
        String encodedUserId = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return Map.of("pk", s("MEMORY_OPERATION#LOCK#" + encodedUserId), "sk", s(SORT_KEY));
    }

    private static void validateOwnerId(String ownerId) {
        Objects.requireNonNull(ownerId, "ownerId must not be null");
        if (ownerId.isBlank() || ownerId.length() > 128) {
            throw new IllegalArgumentException("ownerId must contain 1 to 128 characters");
        }
    }

    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(String value) { return AttributeValue.builder().n(value).build(); }
    private static AttributeValue n(long value) { return n(Long.toString(value)); }
    private static String readString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.s() == null) throw new IllegalStateException("Malformed distributed lock " + name);
        return value.s();
    }
    private static String nullableString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        return value == null ? null : value.s();
    }
    private static BigInteger readBigInteger(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.n() == null) throw new IllegalStateException("Malformed distributed lock " + name);
        return new BigInteger(value.n());
    }
    private static long readLong(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.n() == null) throw new IllegalStateException("Malformed distributed lock " + name);
        return Long.parseLong(value.n());
    }
}
