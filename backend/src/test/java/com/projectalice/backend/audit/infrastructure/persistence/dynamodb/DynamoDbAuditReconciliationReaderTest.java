package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.projectalice.backend.audit.application.port.AuditRepository.OutboxRef;
import com.projectalice.backend.audit.domain.AuditDeliveryCursor;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ItemResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactGetItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactGetItemsResponse;

class DynamoDbAuditReconciliationReaderTest {
    private static final Instant AT = Instant.parse("2026-11-29T12:34:56.123Z");
    private static final OutboxRef REF = new OutboxRef("user/日本", 7, "event-id");
    private static final AuditEvent EVENT = new AuditEvent(REF.eventId(), REF.userId(), REF.sequence(),
            "OPERATION_CREATED", "INFO", "SYSTEM", "actor", "OPERATION", "target", "operation",
            null, "correlation", AT, 1, "{}", "hash", "v1");
    private static final AuditOutbox OUTBOX = new AuditOutbox(REF.eventId(), REF.userId(), REF.sequence(),
            "OPERATION_CREATED", "INFO", AT, 1, "{}", AuditOutboxStatus.PROCESSING,
            2, null, "owner", 4, AT.plusSeconds(60), null, AT);
    private static final AuditDeliveryCursor CURSOR = new AuditDeliveryCursor(REF.userId(), 6, 3);
    private DynamoDbClient client;
    private DynamoDbAuditReconciliationReader reader;

    @BeforeEach
    void setUp() {
        client = mock(DynamoDbClient.class);
        reader = new DynamoDbAuditReconciliationReader(client, new AuditTableNames("events", "coordination"));
    }

    @Test
    void requestsThreeDistinctCompleteKeysInOrderAndMapsAllItems() {
        respond(item(DynamoDbAuditMapper.eventItem(EVENT)), item(DynamoDbAuditMapper.outboxItem(OUTBOX)),
                item(DynamoDbAuditMapper.cursorItem(CURSOR)));
        var snapshot = reader.read(REF, AT);
        assertEquals(Optional.of(EVENT), snapshot.event());
        assertEquals(Optional.of(OUTBOX), snapshot.outbox());
        assertEquals(Optional.of(CURSOR), snapshot.cursor());

        var captor = ArgumentCaptor.forClass(TransactGetItemsRequest.class);
        verify(client).transactGetItems(captor.capture());
        verifyNoMoreInteractions(client);
        var actions = captor.getValue().transactItems();
        assertEquals(3, actions.size());
        assertEquals(List.of("events", "coordination", "coordination"),
                actions.stream().map(action -> action.get().tableName()).toList());
        assertEquals(DynamoDbAuditKeys.eventKey(REF.userId(), AT, REF.eventId()), actions.get(0).get().key());
        assertEquals(DynamoDbAuditKeys.outboxKey(REF.userId(), REF.sequence(), REF.eventId()), actions.get(1).get().key());
        assertEquals(DynamoDbAuditKeys.cursorKey(REF.userId()), actions.get(2).get().key());
        assertEquals(3, actions.stream().map(action -> action.get().key()).distinct().count());
    }

    @Test
    void preservesEveryCombinationOfAbsentItemsInItsOriginalPosition() {
        var present = List.of(item(DynamoDbAuditMapper.eventItem(EVENT)), item(DynamoDbAuditMapper.outboxItem(OUTBOX)),
                item(DynamoDbAuditMapper.cursorItem(CURSOR)));
        for (int mask = 0; mask < 8; mask++) {
            var responses = new ArrayList<ItemResponse>();
            for (int i = 0; i < 3; i++) responses.add((mask & (1 << i)) == 0 ? ItemResponse.builder().build() : present.get(i));
            respond(responses.toArray(ItemResponse[]::new));
            var snapshot = reader.read(REF, AT);
            assertEquals((mask & 1) == 0 ? Optional.empty() : Optional.of(EVENT), snapshot.event());
            assertEquals((mask & 2) == 0 ? Optional.empty() : Optional.of(OUTBOX), snapshot.outbox());
            assertEquals((mask & 4) == 0 ? Optional.empty() : Optional.of(CURSOR), snapshot.cursor());
        }
    }

    @Test
    void sdkErrorsArePropagatedNotConvertedToAbsence() {
        var failure = SdkClientException.builder().message("read failed").build();
        when(client.transactGetItems(any(TransactGetItemsRequest.class))).thenThrow(failure);
        assertSame(failure, assertThrows(SdkClientException.class, () -> reader.read(REF, AT)));
    }

    @Test
    void missingWrongSizedAndNullResponsesAreRejected() {
        for (TransactGetItemsResponse response : List.of(
                TransactGetItemsResponse.builder().build(),
                TransactGetItemsResponse.builder().responses(List.of()).build(),
                TransactGetItemsResponse.builder().responses(ItemResponse.builder().build()).build(),
                TransactGetItemsResponse.builder().responses(List.of(ItemResponse.builder().build(),
                        ItemResponse.builder().build(), ItemResponse.builder().build(), ItemResponse.builder().build())).build())) {
            when(client.transactGetItems(any(TransactGetItemsRequest.class))).thenReturn(response);
            assertThrows(IllegalStateException.class, () -> reader.read(REF, AT));
        }
        when(client.transactGetItems(any(TransactGetItemsRequest.class))).thenReturn(null);
        assertThrows(IllegalStateException.class, () -> reader.read(REF, AT));

        var malformed = mock(TransactGetItemsResponse.class);
        when(malformed.hasResponses()).thenReturn(true);
        when(malformed.responses()).thenReturn(java.util.Arrays.asList(ItemResponse.builder().build(), null,
            ItemResponse.builder().build()));
        when(client.transactGetItems(any(TransactGetItemsRequest.class))).thenReturn(malformed);
        assertThrows(IllegalStateException.class, () -> reader.read(REF, AT));
    }

    @Test
    void malformedPresentItemAndUnknownMapperValuesAreNotMissing() {
        ItemResponse absent = ItemResponse.builder().build();
        respond(ItemResponse.builder().item(Map.of()).build(), absent, absent);
        assertThrows(IllegalStateException.class, () -> reader.read(REF, AT));

        respond(item(Map.of("eventId", DynamoDbAuditKeys.s("event-id"))), absent, absent);
        assertThrows(IllegalArgumentException.class, () -> reader.read(REF, AT));

        Map<String, AttributeValue> unknown = new HashMap<>(DynamoDbAuditMapper.outboxItem(OUTBOX));
        unknown.put("eventType", DynamoDbAuditKeys.s("NOT_A_KNOWN_EVENT_TYPE"));
        respond(absent, item(unknown), absent);
        assertThrows(IllegalArgumentException.class, () -> reader.read(REF, AT));
    }

    private void respond(ItemResponse... responses) {
        when(client.transactGetItems(any(TransactGetItemsRequest.class)))
                .thenReturn(TransactGetItemsResponse.builder().responses(responses).build());
    }

    private static ItemResponse item(Map<String, AttributeValue> value) {
        return ItemResponse.builder().item(value).build();
    }
}