package com.projectalice.backend.operation.infrastructure.persistence.dynamodb;

import static com.projectalice.backend.operation.infrastructure.persistence.dynamodb.DynamoDbOperationKeys.*;

import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationChange;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionCheck;
import software.amazon.awssdk.services.dynamodb.model.Delete;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

public final class DynamoDbOperationRepository implements OperationRepository {
    private static final long RENEW_INTERVAL_MILLIS = 20_000L;
    private final DynamoDbClient client;
    private final String tableName;
    private final DynamoDbAuditActionFactory auditActionFactory;

    public DynamoDbOperationRepository(DynamoDbClient client, String tableName,
                                       DynamoDbAuditActionFactory auditActionFactory) {
        this.client = java.util.Objects.requireNonNull(client);
        this.tableName = java.util.Objects.requireNonNull(tableName);
        this.auditActionFactory = java.util.Objects.requireNonNull(auditActionFactory, "auditActionFactory must not be null");
    }

    @Override
    public CreateResult create(OperationChange initial, String rawIdempotencyKey,
                               String digest, DistributedLockLease lease, Instant now) {
        Operation operation = initial.operation();
        String hash = keyHash(rawIdempotencyKey);
        Map<String, AttributeValue> bindingKey = bindingKey(operation.userId(), hash);

        Optional<Map<String, AttributeValue>> existing = strongBinding(bindingKey);
        if (existing.isPresent()) {
            Map<String, AttributeValue> item = existing.get();
            if (!digest.equals(nullableString(item, "requestDigest"))) throw new IdempotencyConflictException("Idempotency digest conflict");
            if ("true".equals(nullableString(item, "cleanupComplete"))) {
                // Cleanup binding reuse is handled as a conditional replacement below.
                if (!reusableBinding(item, now)) throw new IdempotencyConflictException("Cleanup is not complete");
                return replaceBinding(initial, item, digest, lease, now);
            }
            String operationId = requiredString(item, "operationId");
            return find(new OperationId(operationId), operation.userId())
                    .map(found -> new CreateResult(found, true))
                    .orElseThrow(() -> new IllegalStateException("Idempotency binding points to missing operation"));
        }

        Map<String, AttributeValue> binding = bindingItem(operation, hash, digest, false);
        Put bindingPut = Put.builder().tableName(tableName).item(binding)
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();

        try {
            java.util.ArrayList<TransactWriteItem> actions = new java.util.ArrayList<>(java.util.List.of(
                    lockCheck(lease, now),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(DynamoDbOperationMapper.toOperationItem(operation))
                            .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(DynamoDbOperationMapper.toHistoryItem(initial.history(), operation.userId(), operation))
                            .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build(),
                    TransactWriteItem.builder().put(bindingPut).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(pendingItem(operation)).conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build()));
            if (auditActionFactory != null) {
                actions.addAll(auditActionFactory.actions(operation.userId(), operation.operationId().value(),
                        operation.correlationId(), com.projectalice.backend.audit.domain.AuditEventType.OPERATION_CREATED, now));
            }
            if (actions.size() > 7) throw new IllegalStateException("Operation create transaction exceeds TXL-017");
            client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(actions).build());
            return new CreateResult(operation, false);
        } catch (TransactionCanceledException conflict) {
            Optional<Map<String, AttributeValue>> winner = strongBinding(bindingKey(operation.userId(), hash));
            if (winner.isPresent()) {
                if (!digest.equals(nullableString(winner.get(), "requestDigest"))) {
                    throw new IdempotencyConflictException("Idempotency digest conflict");
                }
                return find(new OperationId(requiredString(winner.get(), "operationId")), operation.userId())
                        .map(found -> new CreateResult(found, true))
                        .orElseThrow(() -> new IllegalStateException("Replaced binding points to missing operation"));
            }
            throw classifyLockOrConflict(conflict);
        }
    }

    @Override
    public Optional<Operation> find(OperationId operationId, String userId) {
        var response = client.getItem(GetItemRequest.builder().tableName(tableName)
                .key(operationKey(userId, operationId.value())).consistentRead(true).build());
        if (response.item().isEmpty()) return Optional.empty();
        return Optional.of(DynamoDbOperationMapper.toDomain(response.item()));
    }

    @Override
    public OperationChange startProcessing(Operation operation, DistributedLockLease lease, Instant now) {
        if (operation.status() != com.projectalice.backend.operation.domain.OperationStatus.PENDING)
            throw new IllegalStateException("Only PENDING operations can start");
        OperationChange change = operation.beginProcessing(now);
        Operation updated = change.operation();
        Put operationPut = Put.builder().tableName(tableName)
                .item(DynamoDbOperationMapper.toOperationItem(updated))
                .conditionExpression("#itemType = :operationType AND #status = :pending AND #version = :expected")
                .expressionAttributeNames(Map.of("#itemType", "itemType", "#status", "status", "#version", "version"))
                .expressionAttributeValues(Map.of(":operationType", s("OPERATION"),
                        ":pending", s("PENDING"), ":expected", n(operation.version())))
                .build();

        try {
            java.util.ArrayList<TransactWriteItem> actions = new java.util.ArrayList<>(java.util.List.of(
                    lockCheck(lease, now),
                    TransactWriteItem.builder().put(operationPut).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(DynamoDbOperationMapper.toHistoryItem(change.history(), operation.userId(), updated)).build()).build(),
                    TransactWriteItem.builder().delete(Delete.builder().tableName(tableName)
                            .key(pendingKey(operation.userId(), operation.operationId().value(), operation.createdAt()))
                            .conditionExpression("attribute_exists(pk) AND attribute_exists(sk)").build()).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(executionRequest(operation, change, now)).build()).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(queueItem(operation, change, now)).build()).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(workerItem(operation, change.history().eventId())).build()).build()));
            if (auditActionFactory != null) {
                actions.addAll(auditActionFactory.actions(operation.userId(), operation.operationId().value(),
                        operation.correlationId(), com.projectalice.backend.audit.domain.AuditEventType.OPERATION_PROCESSING_STARTED, now));
            }
            if (actions.size() > 9) throw new IllegalStateException("PENDING processing transaction exceeds TXL-018");
            client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(actions).build());
            return change;
        } catch (TransactionCanceledException conflict) {
            throw classifyLockOrConflict(conflict);
        }
    }

    @Override
    public OperationChange persistChange(Operation operationBefore, OperationChange change,
                                         DistributedLockLease lease, Instant now) {
        Operation before = operationBefore;
        Operation after = change.operation();
        Put operationPut = Put.builder().tableName(tableName)
                .item(DynamoDbOperationMapper.toOperationItem(after))
                .conditionExpression("#itemType = :operationType AND #status = :beforeStatus AND #version = :expected")
                .expressionAttributeNames(Map.of("#itemType", "itemType", "#status", "status", "#version", "version"))
                .expressionAttributeValues(Map.of(":operationType", s("OPERATION"),
                        ":beforeStatus", s(before.status().name()), ":expected", n(before.version())))
                .build();

        java.util.ArrayList<TransactWriteItem> actions = new java.util.ArrayList<>();
        actions.add(lockCheck(lease, now));
        actions.add(TransactWriteItem.builder().put(operationPut).build());
        actions.add(TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                .item(DynamoDbOperationMapper.toHistoryItem(change.history(), after.userId(), after)).build()).build());
        if (change.history().fromStatus() == com.projectalice.backend.operation.domain.OperationStatus.PENDING
                && change.history().toStatus() == com.projectalice.backend.operation.domain.OperationStatus.CANCELLED) {
            actions.add(TransactWriteItem.builder().delete(Delete.builder().tableName(tableName)
                    .key(pendingKey(after.userId(), after.operationId().value(), after.createdAt()))
                    .conditionExpression("attribute_exists(pk) AND attribute_exists(sk)").build()).build());
        }
        if (actions.size() > 9) throw new IllegalStateException("Operation transaction exceeds TXL ledger");
        try {
            client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(actions).build());
            return change;
        } catch (TransactionCanceledException conflict) {
            throw classifyLockOrConflict(conflict);
        }
    }

    private CreateResult replaceBinding(OperationChange initial, Map<String, AttributeValue> old,
                                        String digest, DistributedLockLease lease, Instant now) {
        Operation operation = initial.operation();
        // Cleanup reuse is a protected Update that removes old TTL attributes and updates only binding fields.
        String hash = requiredString(old, "keyHash");
        Update update = Update.builder().tableName(tableName).key(bindingKey(operation.userId(), hash))
                .updateExpression("SET #operationId = :operationId, #requestDigest = :digest, "
                        + "#cleanupComplete = :false REMOVE #ttl")
                .conditionExpression("#cleanupComplete = :true AND #expiresAtEpochSeconds <= :now")
                .expressionAttributeNames(Map.of("#operationId", "operationId", "#requestDigest", "requestDigest",
                        "#cleanupComplete", "cleanupComplete", "#expiresAtEpochSeconds", "expiresAtEpochSeconds", "#ttl", "ttl"))
                .expressionAttributeValues(Map.of(":operationId", s(operation.operationId().value()),
                        ":digest", s(digest), ":false", s("false"), ":true", s("true"),
                        ":now", n(now.getEpochSecond()))).build();

        try {
            java.util.ArrayList<TransactWriteItem> actions = new java.util.ArrayList<>(java.util.List.of(
                    lockCheck(lease, now),
                    TransactWriteItem.builder().update(update).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(DynamoDbOperationMapper.toOperationItem(operation)).build()).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(DynamoDbOperationMapper.toHistoryItem(initial.history(), operation.userId(), operation))
                            .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build(),
                    TransactWriteItem.builder().put(Put.builder().tableName(tableName)
                            .item(pendingItem(operation)).conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build()));
            if (auditActionFactory != null) {
                actions.addAll(auditActionFactory.actions(operation.userId(), operation.operationId().value(),
                        operation.correlationId(), com.projectalice.backend.audit.domain.AuditEventType.OPERATION_CREATED, now));
            }
            if (actions.size() > 7) throw new IllegalStateException("Operation create binding reuse transaction exceeds TXL-017");
            client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(actions).build());
            return new CreateResult(operation, false);
        } catch (TransactionCanceledException conflict) {
            Optional<Map<String, AttributeValue>> winner = strongBinding(bindingKey(operation.userId(), hash));
            if (winner.isPresent()) {
                if (!digest.equals(nullableString(winner.get(), "requestDigest"))) {
                    throw new IdempotencyConflictException("Idempotency digest conflict");
                }
                return find(new OperationId(requiredString(winner.get(), "operationId")), operation.userId())
                        .map(found -> new CreateResult(found, true))
                        .orElseThrow(() -> new IllegalStateException("Replaced binding points to missing operation"));
            }
            throw classifyLockOrConflict(conflict);
        }
    }

    private Optional<Map<String, AttributeValue>> strongBinding(Map<String, AttributeValue> key) {
        var response = client.getItem(GetItemRequest.builder().tableName(tableName).key(key).consistentRead(true).build());
        return response.item().isEmpty() ? Optional.empty() : Optional.of(response.item());
    }

    private boolean reusableBinding(Map<String, AttributeValue> item, Instant now) {
        AttributeValue ttlAttribute = item.get("expiresAtEpochSeconds");
        if (ttlAttribute == null || ttlAttribute.n() == null) return false;
        return Long.parseLong(ttlAttribute.n()) <= now.getEpochSecond();
    }

    private Map<String, AttributeValue> bindingItem(Operation operation, String hash, String digest, boolean cleanupComplete) {
        Map<String, AttributeValue> item = new HashMap<>(bindingKey(operation.userId(), hash));
        item.put("itemType", s("OPERATION_IDEMPOTENCY_BINDING"));
        item.put("schemaVersion", n(1));
        item.put("keyHash", s(hash));
        item.put("operationId", s(operation.operationId().value()));
        item.put("operationType", s(operation.operationType()));
        item.put("requestDigest", s(digest));
        item.put("cleanupComplete", s(Boolean.toString(cleanupComplete)));
        item.put("createdAt", s(operation.createdAt().toString()));
        return item;
    }

    private Map<String, AttributeValue> pendingItem(Operation operation) {
        Map<String, AttributeValue> item = new HashMap<>(pendingKey(operation.userId(), operation.operationId().value(), operation.createdAt()));
        item.put("itemType", s("OPERATION_PENDING_INDEX"));
        item.put("operationId", s(operation.operationId().value()));
        item.put("createdAt", s(operation.createdAt().toString()));
        item.put("status", s("PENDING"));
        return item;
    }

    private Map<String, AttributeValue> executionRequest(Operation operation, OperationChange change, Instant now) {
        Map<String, AttributeValue> item = new HashMap<>(executionKey(operation.userId(), operation.operationId().value(), operation.version(), change.history().eventId()));
        item.put("itemType", s("OPERATION_EXECUTION_REQUEST"));
        item.put("eventId", s(change.history().eventId()));
        item.put("operationId", s(operation.operationId().value()));
        item.put("sourceVersion", n(operation.version()));
        item.put("createdAt", s(now.toString()));
        item.put("immutable", b(true));
        return item;
    }

    private Map<String, AttributeValue> queueItem(Operation operation, OperationChange change, Instant dueAt) {
        Map<String, AttributeValue> item = new HashMap<>(queueKey(operation.operationId().value(), change.history().eventId(), dueAt));
        item.put("itemType", s("OPERATION_EXECUTION_QUEUE"));
        item.put("eventId", s(change.history().eventId()));
        item.put("operationPk", s(operationPk(operation.userId(), operation.operationId().value())));
        item.put("requestSk", s("EXECUTION#" + "%020d".formatted(operation.version()) + "#" + change.history().eventId()));
        item.put("dueTimeEpochMillis", n(dueAt.toEpochMilli()));
        item.put("deliveryStatus", s("REQUESTED"));
        item.put("deliveryRetryCount", n(0));
        item.put("claimEpoch", n(0));
        return item;
    }

    private Map<String, AttributeValue> workerItem(Operation operation, String eventId) {
        Map<String, AttributeValue> item = new HashMap<>(workerKey(operation.userId(), operation.operationId().value(), eventId));
        item.put("itemType", s("OPERATION_WORKER_STATE"));
        item.put("eventId", s(eventId));
        item.put("status", s("REQUESTED"));
        item.put("claimEpoch", n(0));
        return item;
    }

    private TransactWriteItem lockCheck(DistributedLockLease lease, Instant now) {
        long safety = now.plusMillis(RENEW_INTERVAL_MILLIS).toEpochMilli();
        return TransactWriteItem.builder().conditionCheck(ConditionCheck.builder().tableName(tableName)
                .key(lockKey(lease.userId())).conditionExpression("#owner = :owner AND #fence = :fence "
                        + "AND #lease > :nowPlusSafety "
                        + "AND attribute_not_exists(#recovery) "
                        + "AND attribute_not_exists(#recoveryOwner) "
                        + "AND attribute_not_exists(#recoveryUntil)")
                .expressionAttributeNames(Map.of("#owner", "ownerId", "#fence", "fencingToken",
                        "#lease", "leaseExpiresAtEpochMillis", "#recovery", "recoveryPendingOperationId",
                        "#recoveryOwner", "recoveryPendingOwnerId", "#recoveryUntil", "recoveryPendingUntilEpochMillis"))
                .expressionAttributeValues(Map.of(":owner", s(lease.ownerId()),
                        ":fence", n(lease.fencingToken().toString()), ":nowPlusSafety", n(safety))).build()).build();
    }

    private RuntimeException classifyLockOrConflict(TransactionCanceledException exception) {
        String reasons = exception.hasCancellationReasons()
                ? exception.cancellationReasons().stream()
                        .map(reason -> reason.code() + ":" + reason.message())
                        .collect(java.util.stream.Collectors.joining(";"))
                : "NO_CANCELLATION_REASONS";
        return new OperationConflictException("Operation transaction conflict: " + reasons, exception);
    }

    private static String requiredString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.s() == null) {
            throw new IllegalStateException("Malformed operation persistence attribute: " + name);
        }
        return value.s();
    }

    private static String nullableString(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        return value == null ? null : value.s();
    }

    private static AttributeValue s(String value) {
        return AttributeValue.builder().s(value).build();
    }

    private static AttributeValue n(long value) {
        return AttributeValue.builder().n(Long.toString(value)).build();
    }

    private static AttributeValue n(String value) {
        return AttributeValue.builder().n(value).build();
    }

    private static AttributeValue b(boolean value) {
        return AttributeValue.builder().bool(value).build();
    }

}
