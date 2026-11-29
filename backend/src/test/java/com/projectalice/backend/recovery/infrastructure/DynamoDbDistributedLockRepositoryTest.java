package com.projectalice.backend.recovery.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.ReturnValue;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemResponse;

class DynamoDbDistributedLockRepositoryTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void acquisitionUsesSharedTableNamespaceAndAtomicIncreasingFence() {
        var update = new AtomicReference<UpdateItemRequest>();
        var repository = new DynamoDbDistributedLockRepository(client(update, null), "memory-table");

        var acquired = repository.tryAcquire("user/1", "owner-1", DistributedLockLease.Priority.NORMAL, NOW)
                .orElseThrow();

        assertEquals("memory-table", update.get().tableName());
        assertEquals("MEMORY_OPERATION#LOCK#dXNlci8x", update.get().key().get("pk").s());
        assertEquals("STATE", update.get().key().get("sk").s());
        assertTrue(update.get().updateExpression().contains("ADD #fence :one"));
        assertTrue(update.get().conditionExpression().contains("attribute_not_exists(#owner) OR #lease <= :now"));
        assertEquals(ReturnValue.ALL_NEW, update.get().returnValues());
        assertEquals(BigInteger.valueOf(8), acquired.fencingToken());
    }

    @Test
    void recoveryAcquisitionRequiresItsPendingOwnerAndNormalAcquisitionCannotBypassPendingRecovery() {
        var update = new AtomicReference<UpdateItemRequest>();
        var repository = new DynamoDbDistributedLockRepository(client(update, null), "memory-table");

        repository.tryAcquire("user-1", "recovery-1", DistributedLockLease.Priority.RECOVERY, NOW);
        assertTrue(update.get().conditionExpression().contains("#pendingOwner = :owner AND #pendingUntil > :now"));

        repository.tryAcquire("user-1", "normal-1", DistributedLockLease.Priority.NORMAL, NOW);
        assertTrue(update.get().conditionExpression().contains("attribute_not_exists(#pendingOwner) OR #pendingUntil <= :now"));
    }

    @Test
    void renewalAndReleaseAreFencedByBothOwnerAndCounter() {
        var update = new AtomicReference<UpdateItemRequest>();
        var repository = new DynamoDbDistributedLockRepository(client(update, null), "memory-table");
        var lease = new DistributedLockLease("user-1", "owner-1", BigInteger.valueOf(8), NOW.plusSeconds(60),
                DistributedLockLease.Priority.NORMAL);

        repository.renew(lease, NOW);
        assertEquals("#owner = :owner AND #fence = :fence AND #lease > :now", update.get().conditionExpression());
        assertEquals("8", update.get().expressionAttributeValues().get(":fence").n());

        repository.release(lease);
        assertEquals("#owner = :owner AND #fence = :fence", update.get().conditionExpression());
        assertTrue(update.get().updateExpression().contains("REMOVE #owner, #ownerType, #lease"));
    }

    @Test
    void ownershipValidationUsesStronglyConsistentReadAndChecksLease() {
        var get = new AtomicReference<GetItemRequest>();
        var repository = new DynamoDbDistributedLockRepository(client(null, get), "memory-table");
        var lease = new DistributedLockLease("user-1", "owner-1", BigInteger.valueOf(8), NOW.plusSeconds(60),
                DistributedLockLease.Priority.NORMAL);

        assertTrue(repository.isCurrentOwner(lease, NOW));
        assertTrue(get.get().consistentRead());
    }

    private static DynamoDbClient client(AtomicReference<UpdateItemRequest> update,
                                         AtomicReference<GetItemRequest> get) {
        return (DynamoDbClient) Proxy.newProxyInstance(DynamoDbClient.class.getClassLoader(),
                new Class<?>[] {DynamoDbClient.class}, (proxy, method, args) -> {
                    if (method.getName().equals("updateItem") && args[0] instanceof UpdateItemRequest request) {
                        update.set(request);
                        return UpdateItemResponse.builder().attributes(Map.of(
                                "ownerId", s("owner-1"), "ownerType", s("NORMAL"),
                                "fencingToken", n("8"), "leaseExpiresAtEpochMillis", n(NOW.plusSeconds(60).toEpochMilli()))).build();
                    }
                    if (method.getName().equals("getItem") && args[0] instanceof GetItemRequest request) {
                        get.set(request);
                        return GetItemResponse.builder().item(Map.of(
                                "ownerId", s("owner-1"), "ownerType", s("NORMAL"),
                                "fencingToken", n("8"), "leaseExpiresAtEpochMillis", n(NOW.plusSeconds(60).toEpochMilli()))).build();
                    }
                    if (method.getName().equals("serviceName")) return "DynamoDb";
                    if (method.getName().equals("close")) return null;
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static AttributeValue s(String value) { return AttributeValue.builder().s(value).build(); }
    private static AttributeValue n(String value) { return AttributeValue.builder().n(value).build(); }
    private static AttributeValue n(long value) { return n(Long.toString(value)); }
}
