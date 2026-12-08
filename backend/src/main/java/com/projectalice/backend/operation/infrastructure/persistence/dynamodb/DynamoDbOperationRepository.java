package com.projectalice.backend.operation.infrastructure.persistence.dynamodb;

import static com.projectalice.backend.operation.infrastructure.persistence.dynamodb.DynamoDbOperationKeys.*;

import com.projectalice.backend.operation.application.port.OperationRepository;
import com.projectalice.backend.operation.domain.Operation;
import com.projectalice.backend.operation.domain.OperationChange;
import com.projectalice.backend.operation.domain.OperationId;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditActionFactory;
import com.projectalice.backend.recovery.domain.DistributedLockLease;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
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
import software.amazon.awssdk.core.SdkBytes;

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
        return createInternal(initial, rawIdempotencyKey, digest, null, lease, now);
    }

    @Override
    public CreateResult create(OperationChange initial, String canonicalIdempotencyKey, String digest,
                               BindingMetadata metadata, DistributedLockLease lease, Instant now) {
        return createInternal(initial, canonicalIdempotencyKey, digest,
                java.util.Objects.requireNonNull(metadata, "metadata must not be null"), lease, now);
    }

    @Override
    public Optional<BindingSnapshot> findBinding(String userId, String canonicalIdempotencyKey) {
        String hash = keyHash(canonicalIdempotencyKey);
        Optional<Map<String, AttributeValue>> found = strongBinding(bindingKey(userId, hash));
        if (found.isEmpty()) return Optional.empty();
        Map<String, AttributeValue> item = found.get();
        requireCurrentBindingFormat(item);
        AttributeValue expiry = item.get("expiresAt");
        if (expiry == null || expiry.s() == null) throw new LegacyBindingConflictException();
        try {
            return Optional.of(new BindingSnapshot(requiredString(item, "operationId"),
                    requiredString(item, "operationType"), requiredString(item, "requestDigest"),
                    Integer.parseInt(requiredNumber(item, "requestSchemaVersion")),
                    Integer.parseInt(requiredNumber(item, "digestVersion")), requiredString(item, "secretVersion"),
                    Instant.parse(expiry.s()), "true".equals(nullableString(item, "cleanupComplete"))));
        } catch (RuntimeException malformed) {
            if (malformed instanceof LegacyBindingConflictException) throw malformed;
            throw new LegacyBindingConflictException();
        }
    }

    private CreateResult createInternal(OperationChange initial, String rawIdempotencyKey,
                               String digest, BindingMetadata metadata, DistributedLockLease lease, Instant now) {
        Operation operation = initial.operation();
        String hash = keyHash(rawIdempotencyKey);
        Map<String, AttributeValue> bindingKey = bindingKey(operation.userId(), hash);

        Optional<Map<String, AttributeValue>> existing = strongBinding(bindingKey);
        if (existing.isPresent()) {
            Map<String, AttributeValue> item = existing.get();
            if (metadata != null) requireCurrentBindingFormat(item);
            if ("true".equals(nullableString(item, "cleanupComplete"))) {
                if (!reusableBinding(item, now)) throw new IdempotencyConflictException("Cleanup is not complete");
                return replaceBinding(initial, item, digest, metadata, lease, now);
            }
            if (!sameRequest(item, operation, digest, metadata)) throw new IdempotencyConflictException("Idempotency request conflict");
            String operationId = requiredString(item, "operationId");
            return find(new OperationId(operationId), operation.userId())
                    .map(found -> new CreateResult(found, true))
                    .orElseThrow(() -> new IllegalStateException("Idempotency binding points to missing operation"));
        }

        Map<String, AttributeValue> binding = bindingItem(operation, hash, digest, metadata, false);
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
                if (metadata != null) requireCurrentBindingFormat(winner.get());
                if (!sameRequest(winner.get(), operation, digest, metadata)) {
                    throw new IdempotencyConflictException("Idempotency request conflict");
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
                            .item(DynamoDbOperationMapper.toHistoryItem(change.history(), operation.userId(), updated))
                            .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build(),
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
        return persistChange(operationBefore, change, lease, now, List.of());
    }

    @Override
    public OperationChange persistChange(Operation operationBefore, OperationChange change,
                                         DistributedLockLease lease, Instant now,
                                         List<TransactWriteItem> additionalActions) {
        Operation before = operationBefore;
        Operation after = change.operation();
        List<TransactWriteItem> extras = List.copyOf(java.util.Objects.requireNonNull(additionalActions));
        if (!extras.isEmpty() && (!after.status().isTerminal(after.failureType())
                || !"MEMORY_EXPORT".equals(after.operationType())))
            throw new IllegalArgumentException("additional terminal actions are only supported for terminal MEMORY_EXPORT changes");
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
                .item(DynamoDbOperationMapper.toHistoryItem(change.history(), after.userId(), after))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build());
        actions.addAll(extras);
        if (change.history().fromStatus() == com.projectalice.backend.operation.domain.OperationStatus.PENDING
                && change.history().toStatus() == com.projectalice.backend.operation.domain.OperationStatus.CANCELLED) {
            actions.add(TransactWriteItem.builder().delete(Delete.builder().tableName(tableName)
                    .key(pendingKey(after.userId(), after.operationId().value(), after.createdAt()))
                    .conditionExpression("attribute_exists(pk) AND attribute_exists(sk)").build()).build());
        }
        if (actions.size() > 100) throw new IllegalStateException("Operation transaction exceeds DynamoDB transaction limit");
        try {
            client.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(actions).build());
            return change;
        } catch (TransactionCanceledException conflict) {
            throw classifyLockOrConflict(conflict);
        }
    }

    private CreateResult replaceBinding(OperationChange initial, Map<String, AttributeValue> old,
                                        String digest, BindingMetadata metadata, DistributedLockLease lease, Instant now) {
        Operation operation = initial.operation();
        // Cleanup reuse is a protected Update that removes old TTL attributes and updates only binding fields.
        AttributeValue storedHash = old.get("keyHash");
        String hash = storedHash != null && storedHash.b() != null
                ? HexFormat.of().formatHex(storedHash.b().asByteArray()) : requiredString(old, "keyHash");
        Map<String, String> names = new HashMap<>(Map.of("#operationId", "operationId", "#operationType", "operationType",
                "#requestDigest", "requestDigest", "#cleanupComplete", "cleanupComplete",
                "#cleanupCompletedAt", "cleanupCompletedAt",
                "#expiresAtEpochSeconds", "expiresAtEpochSeconds", "#ttl", "ttl"));
        Map<String, AttributeValue> values = new HashMap<>(Map.of(":operationId", s(operation.operationId().value()),
                ":operationType", s(operation.operationType()), ":digest", s(digest),
                ":false", s("false"), ":true", s("true"), ":now", n(now.getEpochSecond())));
        String set = "SET #operationId = :operationId, #operationType = :operationType, #requestDigest = :digest, #cleanupComplete = :false";
        if (metadata != null) {
            names.put("#requestSchemaVersion", "requestSchemaVersion"); names.put("#digestVersion", "digestVersion");
            names.put("#secretVersion", "secretVersion"); names.put("#keyHash", "keyHash"); names.put("#expiresAt", "expiresAt");
            values.put(":requestSchemaVersion", n(metadata.requestSchemaVersion())); values.put(":digestVersion", n(metadata.digestVersion()));
            values.put(":secretVersion", s(metadata.secretVersion())); values.put(":keyHash", AttributeValue.builder()
                    .b(SdkBytes.fromByteArray(HexFormat.of().parseHex(hash))).build());
            values.put(":expiresAt", s(operation.createdAt().plus(90, ChronoUnit.DAYS).toString()));
            set += ", #requestSchemaVersion = :requestSchemaVersion, #digestVersion = :digestVersion, #secretVersion = :secretVersion, #keyHash = :keyHash, #expiresAt = :expiresAt";
        }
        Update update = Update.builder().tableName(tableName).key(bindingKey(operation.userId(), hash))
                .updateExpression(set + " REMOVE #ttl, #expiresAtEpochSeconds, #cleanupCompletedAt")
                .conditionExpression("#cleanupComplete = :true AND #expiresAtEpochSeconds <= :now")
                .expressionAttributeNames(names).expressionAttributeValues(values).build();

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
                if (metadata != null) requireCurrentBindingFormat(winner.get());
                if (!sameRequest(winner.get(), operation, digest, metadata)) {
                    throw new IdempotencyConflictException("Idempotency request conflict");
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

    private boolean sameRequest(Map<String, AttributeValue> binding, Operation operation, String digest, BindingMetadata metadata) {
        String previous = nullableString(binding, "requestDigest");
        boolean digestMatches = previous != null && MessageDigest.isEqual(
                digest.getBytes(StandardCharsets.US_ASCII), previous.getBytes(StandardCharsets.US_ASCII));
        if (!digestMatches || !operation.operationType().equals(nullableString(binding, "operationType"))) return false;
        if (metadata == null) return true;
        return numberEquals(binding.get("requestSchemaVersion"), metadata.requestSchemaVersion())
                && numberEquals(binding.get("digestVersion"), metadata.digestVersion())
                && metadata.secretVersion().equals(nullableString(binding, "secretVersion"));
    }

    private static boolean numberEquals(AttributeValue value, int expected) {
        if (value == null || value.n() == null) return false;
        try { return Integer.parseInt(value.n()) == expected; }
        catch (NumberFormatException malformed) { return false; }
    }

    private void requireCurrentBindingFormat(Map<String, AttributeValue> item) {
        AttributeValue keyHash = item.get("keyHash");
        if (item.get("requestSchemaVersion") == null || item.get("digestVersion") == null
                || item.get("secretVersion") == null || keyHash == null || keyHash.b() == null) {
            throw new LegacyBindingConflictException();
        }
    }

    private Map<String, AttributeValue> bindingItem(Operation operation, String hash, String digest,
                                                    BindingMetadata metadata, boolean cleanupComplete) {
        Map<String, AttributeValue> item = new HashMap<>(bindingKey(operation.userId(), hash));
        item.put("itemType", s("OPERATION_IDEMPOTENCY_BINDING"));
        item.put("schemaVersion", n(1));
        if (metadata == null) item.put("keyHash", s(hash));
        else {
            item.put("keyHash", AttributeValue.builder().b(SdkBytes.fromByteArray(HexFormat.of().parseHex(hash))).build());
            item.put("requestSchemaVersion", n(metadata.requestSchemaVersion()));
            item.put("digestVersion", n(metadata.digestVersion()));
            item.put("secretVersion", s(metadata.secretVersion()));
            item.put("expiresAt", s(operation.createdAt().plus(90, ChronoUnit.DAYS).toString()));
        }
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

    private static String requiredNumber(Map<String, AttributeValue> item, String name) {
        AttributeValue value = item.get(name);
        if (value == null || value.n() == null) throw new LegacyBindingConflictException();
        return value.n();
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
