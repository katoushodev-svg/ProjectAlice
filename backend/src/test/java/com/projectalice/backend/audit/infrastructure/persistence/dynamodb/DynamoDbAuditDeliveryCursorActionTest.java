package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DynamoDbAuditDeliveryCursorActionTest {
    private static final AuditTableNames TABLES = new AuditTableNames("events", "coordination");
    private static final String USER = "user/日本";

    @Test
    void firstSequenceBuildsConditionalPutWithCompleteInitialCursor() {
        var action = DynamoDbAuditDeliveryCursorAction.build(TABLES, USER, 1, Optional.empty());

        assertNull(action.update());
        var put = action.put();
        assertNotNull(put);
        assertEquals("coordination", put.tableName());
        assertEquals("attribute_not_exists(pk) AND attribute_not_exists(sk)", put.conditionExpression());
        assertEquals(DynamoDbAuditMapper.cursorItem(new AuditDeliveryCursor(USER, 1, 1)), put.item());
        assertEquals(7, put.item().size());
        assertEquals("AUDIT_DELIVERY_CURSOR", put.item().get("itemType").s());
        assertEquals(USER, put.item().get("userId").s());
        assertEquals("1", put.item().get("lastDeliveredSequence").n());
        assertEquals("1", put.item().get("version").n());
    }

    @Test
    void existingCursorBuildsConditionalUpdateForPreviousSequenceAndObservedVersion() {
        var action = DynamoDbAuditDeliveryCursorAction.build(
                TABLES, USER, 42, Optional.of(new AuditDeliveryCursor(USER, 41, 7)));

        assertNull(action.put());
        var update = action.update();
        assertNotNull(update);
        assertEquals("coordination", update.tableName());
        assertEquals(DynamoDbAuditKeys.cursorKey(USER), update.key());
        assertEquals("SET #lastDeliveredSequence = :next, #version = :nextVersion", update.updateExpression());
        assertEquals("attribute_exists(pk) AND attribute_exists(sk) AND #userId = :userId"
                + " AND #lastDeliveredSequence = :previous AND #version = :expectedVersion", update.conditionExpression());
        assertEquals(Map.of("#userId", "userId", "#lastDeliveredSequence", "lastDeliveredSequence",
                "#version", "version"), update.expressionAttributeNames());
        assertEquals(Map.of(":userId", DynamoDbAuditKeys.s(USER), ":previous", DynamoDbAuditKeys.n(41),
                ":expectedVersion", DynamoDbAuditKeys.n(7), ":next", DynamoDbAuditKeys.n(42),
                ":nextVersion", DynamoDbAuditKeys.n(8)), update.expressionAttributeValues());
    }

    @Test
    void rejectsUnresolvedExistingFirstCursorAndMissingLaterCursor() {
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditDeliveryCursorAction.build(
                TABLES, USER, 1, Optional.of(new AuditDeliveryCursor(USER, 0, 1))));
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditDeliveryCursorAction.build(
                TABLES, USER, 1, Optional.of(new AuditDeliveryCursor(USER, 1, 1))));
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditDeliveryCursorAction.build(
                TABLES, USER, 2, Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditDeliveryCursorAction.build(
                TABLES, USER, Long.MAX_VALUE, Optional.empty()));
    }

    @Test
    void rejectsMismatchedIdentityAndNonconsecutiveSequences() {
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditDeliveryCursorAction.build(
                TABLES, USER, 2, Optional.of(new AuditDeliveryCursor("another-user", 1, 1))));
        for (long previous : new long[] {0, 2, 3, Long.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditDeliveryCursorAction.build(
                    TABLES, USER, 2, Optional.of(new AuditDeliveryCursor(USER, previous, 1))));
        }
    }

    @Test
    void preventsOverflowAndAllowsMaximumRepresentableValues() {
        assertThrows(IllegalStateException.class, () -> DynamoDbAuditDeliveryCursorAction.build(
                TABLES, USER, 2, Optional.of(new AuditDeliveryCursor(USER, 1, Long.MAX_VALUE))));
        var update = DynamoDbAuditDeliveryCursorAction.build(TABLES, USER, Long.MAX_VALUE,
                Optional.of(new AuditDeliveryCursor(USER, Long.MAX_VALUE - 1, Long.MAX_VALUE - 1))).update();
        assertEquals(Long.toString(Long.MAX_VALUE), update.expressionAttributeValues().get(":next").n());
        assertEquals(Long.toString(Long.MAX_VALUE), update.expressionAttributeValues().get(":nextVersion").n());
    }

    @Test
    void rejectsInvalidInputs() {
        assertThrows(NullPointerException.class, () -> DynamoDbAuditDeliveryCursorAction.build(null, USER, 1, Optional.empty()));
        assertThrows(NullPointerException.class, () -> DynamoDbAuditDeliveryCursorAction.build(TABLES, null, 1, Optional.empty()));
        assertThrows(NullPointerException.class, () -> DynamoDbAuditDeliveryCursorAction.build(TABLES, USER, 1, null));
        assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditDeliveryCursorAction.build(TABLES, " ", 1, Optional.empty()));
        for (long sequence : new long[] {0, -1, Long.MIN_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> DynamoDbAuditDeliveryCursorAction.build(TABLES, USER, sequence, Optional.empty()));
        }
    }
}
