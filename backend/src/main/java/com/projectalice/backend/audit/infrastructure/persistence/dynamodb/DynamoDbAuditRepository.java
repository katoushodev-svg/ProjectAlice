package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import com.projectalice.backend.audit.application.port.AuditRepository;
import com.projectalice.backend.audit.application.port.AuditRepository.OpaquePageCursor;
import com.projectalice.backend.audit.application.port.AuditRepository.OutboxPage;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditSequence;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.Update;

public final class DynamoDbAuditRepository implements AuditRepository {
    private final DynamoDbClient client;
    private final AuditTableNames tableNames;

    public DynamoDbAuditRepository(DynamoDbClient client, AuditTableNames tableNames) {
        this.client = Objects.requireNonNull(client, "client must not be null");
        this.tableNames = Objects.requireNonNull(tableNames, "tableNames must not be null");
    }

    @Override
    public Optional<AuditSequence> findSequence(String userId) {
        var response = client.getItem(GetItemRequest.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.sequenceKey(userId))
                .consistentRead(true)
                .build());
        return response.item().isEmpty() ? Optional.empty()
                : Optional.of(DynamoDbAuditMapper.toSequence(response.item()));
    }

    @Override
    public Optional<AuditOutbox> findOutbox(String userId, long sequence, String eventId) {
        var response = client.getItem(GetItemRequest.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.outboxKey(userId, sequence, eventId))
                .consistentRead(true)
                .build());
        return response.item().isEmpty() ? Optional.empty()
                : Optional.of(DynamoDbAuditMapper.toOutbox(response.item()));
    }

    @Override
    public Optional<AuditDeliveryCursor> findCursor(String userId) {
        var response = client.getItem(GetItemRequest.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.cursorKey(userId))
                .consistentRead(true)
                .build());
        return response.item().isEmpty() ? Optional.empty()
                : Optional.of(DynamoDbAuditMapper.toCursor(response.item()));
    }

    @Override
    public Optional<AuditEvent> findEvent(String userId, java.time.Instant timestamp, String eventId) {
        var response = client.getItem(GetItemRequest.builder()
                .tableName(tableNames.eventTableName())
                .key(DynamoDbAuditKeys.eventKey(userId, timestamp, eventId))
                .consistentRead(true)
                .build());
        return response.item().isEmpty() ? Optional.empty()
                : Optional.of(DynamoDbAuditMapper.toEvent(response.item()));
    }

    @Override
    public boolean saveEventIfAbsent(AuditEvent event) {
        Put put = Put.builder()
                .tableName(tableNames.eventTableName())
                .item(DynamoDbAuditMapper.eventItem(event))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();
        try {
            client.transactWriteItems(TransactWriteItemsRequest.builder()
                    .transactItems(java.util.List.of(TransactWriteItem.builder().put(put).build()))
                    .build());
            return true;
        } catch (TransactionCanceledException duplicate) {
            return false;
        }
    }

    @Override
    public OutboxPage pageOutboxShard(int shard, int limit, OpaquePageCursor cursor) {
        if (shard < 0 || shard > 7) throw new IllegalArgumentException("invalid shard");
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("invalid page size");
        Map<String, AttributeValue> exclusiveStartKey = DynamoDbOpaquePageCursorCodec.decode(cursor);
        if (exclusiveStartKey != null && exclusiveStartKey.containsKey("pk")) {
            AttributeValue cursorPk = exclusiveStartKey.get("pk");
            String expectedPk = "OUTBOX#AUDIT#SHARD#" + "%02d".formatted(shard);
            if (cursorPk == null || cursorPk.s() == null || !expectedPk.equals(cursorPk.s())) {
                throw new IllegalArgumentException("Opaque cursor belongs to a different shard");
            }
        }
        var request = software.amazon.awssdk.services.dynamodb.model.QueryRequest.builder()
                .tableName(tableNames.coordinationTableName())
                .keyConditionExpression("#pk = :pk")
                .expressionAttributeNames(Map.of("#pk", "pk"))
                .expressionAttributeValues(Map.of(":pk", AttributeValue.builder()
                        .s("OUTBOX#AUDIT#SHARD#" + "%02d".formatted(shard)).build()))
                .exclusiveStartKey(exclusiveStartKey == null || exclusiveStartKey.isEmpty()
                        ? null : exclusiveStartKey)
                .limit(limit)
                .consistentRead(true)
                .build();
        var response = client.query(request);
        java.util.List<AuditOutbox> items = response.items().stream()
                .map(DynamoDbAuditMapper::toOutbox)
                .toList();
        OpaquePageCursor nextCursor = DynamoDbOpaquePageCursorCodec.encode(response.lastEvaluatedKey());
        return new OutboxPage(items, nextCursor);
    }

    public TransactWriteItem sequenceUpdateAction(String userId, AuditSequence current) {
        Update update = Update.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.sequenceKey(userId))
                .updateExpression("SET #lastSequence = :next, #version = :nextVersion")
                .conditionExpression("#lastSequence = :current AND #version = :version")
                .expressionAttributeNames(Map.of(
                        "#lastSequence", "lastSequence", "#version", "version"))
                .expressionAttributeValues(Map.of(
                        ":next", DynamoDbAuditKeys.n(current.nextSequence()),
                        ":nextVersion", DynamoDbAuditKeys.n(current.version() + 1),
                        ":current", DynamoDbAuditKeys.n(current.lastSequence()),
                        ":version", DynamoDbAuditKeys.n(current.version())))
                .build();
        return TransactWriteItem.builder().update(update).build();
    }

    public TransactWriteItem outboxPutAction(AuditOutbox outbox) {
        Put put = Put.builder()
                .tableName(tableNames.coordinationTableName())
                .item(DynamoDbAuditMapper.outboxItem(outbox))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();
        return TransactWriteItem.builder().put(put).build();
    }

    public Update cursorAdvanceUpdate(AuditDeliveryCursor current, long sequence) {
        AuditDeliveryCursor next = current.advance(sequence);
        return Update.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.cursorKey(current.userId()))
                .updateExpression("SET #lastDeliveredSequence = :next, #version = :nextVersion")
                .conditionExpression("#lastDeliveredSequence = :current AND #version = :version")
                .expressionAttributeNames(Map.of(
                        "#lastDeliveredSequence", "lastDeliveredSequence", "#version", "version"))
                .expressionAttributeValues(Map.of(
                        ":next", DynamoDbAuditKeys.n(sequence),
                        ":nextVersion", DynamoDbAuditKeys.n(next.version()),
                        ":current", DynamoDbAuditKeys.n(current.lastDeliveredSequence()),
                        ":version", DynamoDbAuditKeys.n(current.version())))
                .build();
    }

    public AuditSequence convergeSequenceAfterConflict(String userId) {
        return findSequence(userId).orElseThrow(() ->
                new IllegalStateException("Audit sequence is unavailable after transaction conflict"));
    }

    public TransactWriteItem sequenceCreateAction(String userId, long initialSequence) {
        if (initialSequence < 1) throw new IllegalArgumentException("initialSequence must be positive");
        AuditSequence sequence = new AuditSequence(userId, initialSequence, 1);
        Put put = Put.builder()
                .tableName(tableNames.coordinationTableName())
                .item(DynamoDbAuditMapper.sequenceItem(sequence))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();
        return TransactWriteItem.builder().put(put).build();
    }
}
