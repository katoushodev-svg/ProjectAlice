package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

class DynamoDbAuditSaveEventTest {
    private final DynamoDbClient client = mock(DynamoDbClient.class);
    private final DynamoDbAuditRepository repository = new DynamoDbAuditRepository(
            client, new AuditTableNames("audit-events", "audit-coordination"));

    @Test
    void successAndConditionalFailureUseOneKeyOnlyPutEvenWhenPayloadDiffers() {
        TransactionCanceledException duplicate = canceled(reason("ConditionalCheckFailed"));
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build())
                .thenThrow(duplicate);
        AuditEvent first = event("first payload");
        AuditEvent second = event("different payload");

        assertTrue(repository.saveEventIfAbsent(first));
        assertFalse(repository.saveEventIfAbsent(second));

        ArgumentCaptor<TransactWriteItemsRequest> requests =
                ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(client, org.mockito.Mockito.times(2)).transactWriteItems(requests.capture());
        var firstRequest = requests.getAllValues().get(0);
        var secondRequest = requests.getAllValues().get(1);
        for (var request : requests.getAllValues()) {
            assertEquals(1, request.transactItems().size());
            var put = request.transactItems().get(0).put();
            assertEquals("audit-events", put.tableName());
            assertEquals("attribute_not_exists(pk) AND attribute_not_exists(sk)", put.conditionExpression());
            assertEquals(DynamoDbAuditKeys.eventKey(first.userId(), first.timestamp(), first.eventId()).get("pk"),
                    put.item().get("pk"));
            assertEquals(DynamoDbAuditKeys.eventKey(first.userId(), first.timestamp(), first.eventId()).get("sk"),
                    put.item().get("sk"));
        }
        assertNotEquals(firstRequest.transactItems().get(0).put().item().get("payload"),
                secondRequest.transactItems().get(0).put().item().get("payload"));
        verifyNoMoreInteractions(client);
    }

    @Test
    void propagatesSingleNonConditionalReasonIncludingNoneConflictAndThrottling() {
        for (String code : List.of("None", "TransactionConflict", "ProvisionedThroughputExceeded",
                "ThrottlingError", "ValidationError", "", "conditionalcheckfailed")) {
            assertPropagated(canceled(reason(code)));
        }
        assertPropagated(canceled(CancellationReason.builder().build()));
    }

    @Test
    void propagatesMissingEmptyAndNullReasons() {
        assertPropagated(TransactionCanceledException.builder().build());
        assertPropagated(TransactionCanceledException.builder().cancellationReasons(List.of()).build());

        TransactionCanceledException nullList = mock(TransactionCanceledException.class);
        when(nullList.cancellationReasons()).thenReturn(null);
        assertPropagated(nullList);

        TransactionCanceledException nullElement = mock(TransactionCanceledException.class);
        when(nullElement.cancellationReasons()).thenReturn(Arrays.asList((CancellationReason) null));
        assertPropagated(nullElement);
    }

    @Test
    void propagatesMultipleReasonsEvenIfOneOrBothAreConditionalFailures() {
        CancellationReason conditional = reason("ConditionalCheckFailed");
        assertPropagated(canceled(conditional, reason("None")));
        assertPropagated(canceled(reason("None"), conditional));
        assertPropagated(canceled(conditional, conditional));
        assertPropagated(canceled(conditional, reason("TransactionConflict")));
    }

    private void assertPropagated(TransactionCanceledException exception) {
        doThrow(exception).when(client).transactWriteItems(any(TransactWriteItemsRequest.class));
        assertSame(exception, assertThrows(TransactionCanceledException.class,
                () -> repository.saveEventIfAbsent(event("payload"))));
    }

    private static CancellationReason reason(String code) {
        return CancellationReason.builder().code(code).build();
    }

    private static TransactionCanceledException canceled(CancellationReason... reasons) {
        return TransactionCanceledException.builder().cancellationReasons(reasons).build();
    }

    private static AuditEvent event(String payload) {
        AuditEvent unhashed = new AuditEvent("event-1", "user-1", 1, "OPERATION_CREATED", "INFO", "SYSTEM",
                "user-1", "OPERATION", "operation-1", "operation-1", null, payload,
                Instant.parse("2026-11-29T00:00:00Z"), 1,
                AuditEventHashV1.payloadV1("operation-1", payload), null, null);
        return AuditEventHashV1.withHash(unhashed);
    }
}
