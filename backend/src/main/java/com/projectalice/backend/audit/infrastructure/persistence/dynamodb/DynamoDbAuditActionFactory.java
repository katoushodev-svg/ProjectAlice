package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.application.SystemAuditEventHashV1;
import com.projectalice.backend.audit.application.port.AuditRepository.ClaimPurpose;
import com.projectalice.backend.audit.domain.AuditEventType;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.domain.AuditSequence;
import com.projectalice.backend.audit.domain.AuditScope;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.Update;

/** Infrastructure-only builder for Audit Sequence + Outbox transaction actions. */
public final class DynamoDbAuditActionFactory {
    private final DynamoDbClient client;
    private final AuditTableNames tableNames;

    public DynamoDbAuditActionFactory(DynamoDbClient client, AuditTableNames tableNames) {
        this.client = Objects.requireNonNull(client);
        this.tableNames = Objects.requireNonNull(tableNames);
    }

    public List<TransactWriteItem> actions(
            String userId,
            String operationId,
            String correlationId,
            AuditEventType eventType,
            Instant occurredAt) {
        AuditSequence current = strongCurrentSequence(userId);
        long sequence = current == null ? 1L : current.nextSequence();

        String eventId = UUID.randomUUID().toString();
        String payload = AuditEventHashV1.payloadV1(operationId, correlationId);
        AuditEvent unhashed = new AuditEvent(eventId, userId, sequence, eventType.name(), "INFO",
                null, null, null, null, operationId, null, correlationId, occurredAt, 1,
                payload, null, null);
        AuditEvent event = AuditEventHashV1.withHash(unhashed);
        AuditOutbox outbox = new AuditOutbox(
                eventId, userId, sequence, eventType.name(), event.severity(), occurredAt, 1, payload,
                AuditOutboxStatus.PENDING,
                0,
                null,
                null,
                0,
                null,
                null,
                occurredAt,
                new AuditOutbox.AuditEventSnapshot(AuditOutbox.AuditEventSnapshot.VERSION_1, event),
                ClaimPurpose.DELIVERY.name());

        TransactWriteItem sequenceAction;
        if (current == null) {
            AuditSequence initial = new AuditSequence(userId, 1L, 1L);
            Put put = Put.builder()
                    .tableName(tableNames.coordinationTableName())
                    .item(DynamoDbAuditMapper.sequenceItem(initial))
                    .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                    .build();
            sequenceAction = TransactWriteItem.builder().put(put).build();
        } else {
            Update update = Update.builder()
                    .tableName(tableNames.coordinationTableName())
                    .key(DynamoDbAuditKeys.sequenceKey(userId))
                    .updateExpression("SET #lastSequence = :next, #version = :nextVersion")
                    .conditionExpression("#lastSequence = :current AND #version = :version")
                    .expressionAttributeNames(Map.of(
                            "#lastSequence", "lastSequence",
                            "#version", "version"))
                    .expressionAttributeValues(Map.of(
                            ":next", n(sequence),
                            ":nextVersion", n(current.version() + 1),
                            ":current", n(current.lastSequence()),
                            ":version", n(current.version())))
                    .build();
            sequenceAction = TransactWriteItem.builder().update(update).build();
        }

        Put outboxPut = Put.builder()
                .tableName(tableNames.coordinationTableName())
                .item(DynamoDbAuditMapper.outboxItem(outbox))
                .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                .build();

        return List.of(sequenceAction, TransactWriteItem.builder().put(outboxPut).build());
    }

    /** Audit actions to append to the same transaction as the Security state mutation(s). */
    public SecurityTransaction securityTransaction(AuditScope scope, String userId, String eventType,
            String payload, Instant occurredAt, List<TransactWriteItem> securityMutations) {
        Objects.requireNonNull(scope, "scope must not be null");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        Objects.requireNonNull(securityMutations, "securityMutations must not be null");
        if (scope == AuditScope.USER && (userId == null || userId.isBlank())) throw new IllegalArgumentException("USER Security Event requires userId");
        if (scope == AuditScope.SYSTEM && userId != null) throw new IllegalArgumentException("SYSTEM Security Event must omit userId");
        AuditEventType type = AuditEventType.fromValue(eventType);
        AuditSequence current = strongCurrentSequence(scope, userId);
        long sequence = current == null ? 1L : current.nextSequence();
        String eventId = UUID.randomUUID().toString();
        AuditEvent event = SystemAuditEventHashV1.withHash(new AuditEvent(eventId, userId, sequence,
                type.name(), "INFO", null, null, null, null, null, null, null, occurredAt,
                1, payload, null, null, scope, 1));
        AuditOutbox outbox = new AuditOutbox(eventId, userId, sequence, type.name(), event.severity(),
                occurredAt, 1, payload, AuditOutboxStatus.PENDING, 0, null, null, 0, null,
                null, occurredAt, new AuditOutbox.AuditEventSnapshot(AuditOutbox.AuditEventSnapshot.VERSION_1, event),
                ClaimPurpose.DELIVERY.name(), scope, 1);

        java.util.ArrayList<TransactWriteItem> actions = new java.util.ArrayList<>(securityMutations);
        actions.add(sequenceAction(scope, userId, current, sequence));
        Map<String, AttributeValue> reservation = Map.of(
                "pk", DynamoDbAuditKeys.s("SYSTEM#SECURITY#AUDIT#EVENT_ID#" + eventId),
                "sk", DynamoDbAuditKeys.s("RESERVATION"),
                "itemType", DynamoDbAuditKeys.s("AUDIT_EVENT_ID_RESERVATION"),
                "scopeType", DynamoDbAuditKeys.s(scope.name()),
                "eventId", DynamoDbAuditKeys.s(eventId),
                "sequence", DynamoDbAuditKeys.n(sequence));
        actions.add(TransactWriteItem.builder().put(Put.builder().tableName(tableNames.coordinationTableName())
                .item(reservation).conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build());
        actions.add(TransactWriteItem.builder().put(Put.builder().tableName(tableNames.coordinationTableName())
                .item(DynamoDbAuditMapper.outboxItem(outbox)).conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build());
        return new SecurityTransaction(event, outbox, List.copyOf(actions));
    }

    public record SecurityTransaction(AuditEvent event, AuditOutbox outbox, List<TransactWriteItem> actions) {}

    private TransactWriteItem sequenceAction(AuditScope scope, String userId, AuditSequence current, long next) {
        if (current == null) {
            AuditSequence initial = new AuditSequence(userId, next, 1, scope);
            return TransactWriteItem.builder().put(Put.builder().tableName(tableNames.coordinationTableName())
                    .item(DynamoDbAuditMapper.sequenceItem(initial))
                    .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)").build()).build();
        }
        Update update = Update.builder().tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.sequenceKey(scope, userId))
                .updateExpression("SET #lastSequence = :next, #version = :nextVersion")
                .conditionExpression("#lastSequence = :current AND #version = :version")
                .expressionAttributeNames(Map.of("#lastSequence", "lastSequence", "#version", "version"))
                .expressionAttributeValues(Map.of(":next", n(next), ":nextVersion", n(current.version() + 1),
                        ":current", n(current.lastSequence()), ":version", n(current.version()))).build();
        return TransactWriteItem.builder().update(update).build();
    }

    private AuditSequence strongCurrentSequence(String userId) {
        return strongCurrentSequence(AuditScope.USER, userId);
    }
    private AuditSequence strongCurrentSequence(AuditScope scope, String userId) {
        Map<String, AttributeValue> item = client.getItem(GetItemRequest.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.sequenceKey(scope, userId))
                .consistentRead(true)
                .build()).item();
        return item == null || item.isEmpty()
                ? null
                : DynamoDbAuditMapper.toSequence(item);
    }

    private static AttributeValue n(long value) {
        return AttributeValue.builder().n(Long.toString(value)).build();
    }
}
