package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.Update;

/** Constructs the cursor action without reading from or writing to DynamoDB. */
final class DynamoDbAuditDeliveryCursorAction {
    private DynamoDbAuditDeliveryCursorAction() {}

    static TransactWriteItem build(
            AuditTableNames tableNames, String userId, long sequence, Optional<AuditDeliveryCursor> observed) {
        Objects.requireNonNull(tableNames, "tableNames must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(observed, "observed must not be null");
        if (userId.isBlank()) throw new IllegalArgumentException("userId must not be blank");
        if (sequence < 1) throw new IllegalArgumentException("sequence must be positive");

        if (sequence == 1) {
            if (observed.isPresent()) {
                throw new IllegalArgumentException("sequence 1 with an existing cursor is unresolved");
            }
            Put put = Put.builder()
                    .tableName(tableNames.coordinationTableName())
                    .item(DynamoDbAuditMapper.cursorItem(new AuditDeliveryCursor(userId, 1, 1)))
                    .conditionExpression("attribute_not_exists(pk) AND attribute_not_exists(sk)")
                    .build();
            return TransactWriteItem.builder().put(put).build();
        }

        AuditDeliveryCursor cursor = observed.orElseThrow(
                () -> new IllegalArgumentException("cursor is required for sequence 2 or greater"));
        if (!userId.equals(cursor.userId())) throw new IllegalArgumentException("cursor userId does not match");
        if (cursor.lastDeliveredSequence() != sequence - 1) {
            throw new IllegalArgumentException("cursor must contain the preceding sequence");
        }
        if (cursor.version() == Long.MAX_VALUE) throw new IllegalStateException("cursor version overflow");

        Update update = Update.builder()
                .tableName(tableNames.coordinationTableName())
                .key(DynamoDbAuditKeys.cursorKey(userId))
                .updateExpression("SET #lastDeliveredSequence = :next, #version = :nextVersion")
                .conditionExpression("attribute_exists(pk) AND attribute_exists(sk)"
                        + " AND #userId = :userId AND #lastDeliveredSequence = :previous"
                        + " AND #version = :expectedVersion")
                .expressionAttributeNames(Map.of(
                        "#userId", "userId",
                        "#lastDeliveredSequence", "lastDeliveredSequence",
                        "#version", "version"))
                .expressionAttributeValues(Map.of(
                        ":userId", DynamoDbAuditKeys.s(userId),
                        ":previous", DynamoDbAuditKeys.n(sequence - 1),
                        ":expectedVersion", DynamoDbAuditKeys.n(cursor.version()),
                        ":next", DynamoDbAuditKeys.n(sequence),
                        ":nextVersion", DynamoDbAuditKeys.n(cursor.version() + 1)))
                .build();
        return TransactWriteItem.builder().update(update).build();
    }
}