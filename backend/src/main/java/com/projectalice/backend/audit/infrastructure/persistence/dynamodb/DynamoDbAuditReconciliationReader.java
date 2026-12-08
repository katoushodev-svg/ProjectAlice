package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import com.projectalice.backend.audit.application.port.AuditRepository.OutboxRef;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.Get;
import software.amazon.awssdk.services.dynamodb.model.ItemResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactGetItem;
import software.amazon.awssdk.services.dynamodb.model.TransactGetItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactGetItemsResponse;

/**
 * Read-only evidence collection, not a fence, claim validation, or delivery authority.
 * Before using a snapshot for reconciliation, the caller must establish the required
 * fence against the old delivery or otherwise establish that it has completed.
 * A snapshot alone cannot exclude a later commit by an in-flight transaction.
 */
public final class DynamoDbAuditReconciliationReader {
    private final DynamoDbClient client;
    private final AuditTableNames tables;

    public DynamoDbAuditReconciliationReader(DynamoDbClient client, AuditTableNames tables) {
        this.client = Objects.requireNonNull(client, "client");
        this.tables = Objects.requireNonNull(tables, "tables");
    }

    /** Immutable domain values as observed together, without any conclusion about their meaning. */
    public record Snapshot(Optional<AuditEvent> event, Optional<AuditOutbox> outbox,
            Optional<AuditDeliveryCursor> cursor) {
        public Snapshot {
            Objects.requireNonNull(event, "event");
            Objects.requireNonNull(outbox, "outbox");
            Objects.requireNonNull(cursor, "cursor");
        }
    }

    public Snapshot read(OutboxRef ref, Instant timestamp) {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(timestamp, "timestamp");
        TransactGetItemsRequest request = TransactGetItemsRequest.builder()
                .transactItems(
                        get(tables.eventTableName(), DynamoDbAuditKeys.eventKey(ref.scope(), ref.userId(), timestamp, ref.eventId())),
                        get(tables.coordinationTableName(), DynamoDbAuditKeys.outboxKey(ref.scope(), ref.userId(), ref.sequence(), ref.eventId())),
                        get(tables.coordinationTableName(), DynamoDbAuditKeys.cursorKey(ref.scope(), ref.userId())))
                .build();
        TransactGetItemsResponse response = client.transactGetItems(request);
        if (response == null || !response.hasResponses() || response.responses().size() != 3) {
            throw new IllegalStateException("Malformed TransactGetItems response: expected three item responses");
        }
        List<ItemResponse> items = response.responses();
        return new Snapshot(map(items.get(0), DynamoDbAuditMapper::toEvent),
                map(items.get(1), DynamoDbAuditMapper::toOutbox),
                map(items.get(2), DynamoDbAuditMapper::toCursor));
    }

    private static TransactGetItem get(String table, Map<String, AttributeValue> key) {
        return TransactGetItem.builder().get(Get.builder().tableName(table).key(key).build()).build();
    }

    private static <T> Optional<T> map(ItemResponse response, Function<Map<String, AttributeValue>, T> mapper) {
        if (response == null) throw new IllegalStateException("Malformed TransactGetItems item response");
        if (!response.hasItem()) return Optional.empty();
        if (response.item().isEmpty()) throw new IllegalStateException("Malformed empty item");
        return Optional.of(mapper.apply(response.item()));
    }
}
