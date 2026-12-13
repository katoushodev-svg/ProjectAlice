package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.application.AuditBackoffPolicy;
import com.projectalice.backend.audit.application.port.AuditRepository;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutbox.AuditEventSnapshot;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsRequest;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItemsResponse;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

class DynamoDbAuditRepositoryDeliveryTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    @Test
    void executesTheThreeActionsAndOnlyReportsSuccessAfterTransactionReturns() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        AuditEvent event = event();
        AuditOutbox processing = outbox(event);
        when(client.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(DynamoDbAuditMapper.outboxItem(processing)).build())
                .thenReturn(GetItemResponse.builder().item(Map.of()).build());
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenReturn(TransactWriteItemsResponse.builder().build());
        var repository = new DynamoDbAuditRepository(client, new AuditTableNames("events", "coordination"));
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                UUID.fromString("00000000-0000-0000-0000-000000000001"), 2, NOW.plusSeconds(60));

        assertEquals(AuditRepository.UpdateOutcome.APPLIED, repository.deliver(claim, NOW));
        ArgumentCaptor<TransactWriteItemsRequest> captor = ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
        verify(client).transactWriteItems(captor.capture());
        assertEquals(3, captor.getValue().transactItems().size());
        assertEquals("events", captor.getValue().transactItems().get(0).put().tableName());
        assertEquals("COMPLETED", captor.getValue().transactItems().get(1).update()
                .expressionAttributeValues().get(":completed").s());
        assertEquals("USER#dXNlcg#AUDIT#DELIVERY", captor.getValue().transactItems().get(2).put()
                .item().get("pk").s());
    }

    @Test
    void transactionTransportFailureIsNeverReportedAsSuccess() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(DynamoDbAuditMapper.outboxItem(outbox(event()))).build())
                .thenReturn(GetItemResponse.builder().item(Map.of()).build());
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class)))
                .thenThrow(SdkClientException.builder().message("timeout").build());
        var repository = new DynamoDbAuditRepository(client, new AuditTableNames("events", "coordination"));
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                UUID.fromString("00000000-0000-0000-0000-000000000001"), 2, NOW.plusSeconds(60));

        assertEquals(AuditRepository.UpdateOutcome.OUTCOME_UNKNOWN, repository.deliver(claim, NOW));
    }

    @Test
    void hashMismatchStopsBeforeTheDeliveryTransaction() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        AuditEvent valid = event();
        AuditEvent changed = new AuditEvent(valid.eventId(), valid.userId(), valid.sequence(), valid.eventType(),
                valid.severity(), valid.actorType(), valid.actorId(), valid.targetType(), valid.targetId(),
                valid.operationId(), valid.recoveryId(), "changed-correlation", valid.timestamp(), valid.schemaVersion(),
                AuditEventHashV1.payloadV1("operation", "changed-correlation"), valid.eventHash(), valid.hashVersion());
        when(client.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(DynamoDbAuditMapper.outboxItem(outbox(changed))).build());
        var repository = new DynamoDbAuditRepository(client, new AuditTableNames("events", "coordination"));
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                UUID.fromString("00000000-0000-0000-0000-000000000001"), 2, NOW.plusSeconds(60));

        assertEquals(AuditRepository.UpdateOutcome.NOT_ELIGIBLE, repository.deliver(claim, NOW));
        verify(client, never()).transactWriteItems(any(TransactWriteItemsRequest.class));
        ArgumentCaptor<UpdateItemRequest> hold = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(client).updateItem(hold.capture());
        assertEquals("AUDIT_INTEGRITY_REVIEW_REQUIRED", hold.getValue().expressionAttributeValues().get(":error").s());
    }

    @Test
    void knownTemporaryCancellationSchedulesRetryWithInjectedEqualJitter() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(DynamoDbAuditMapper.outboxItem(outbox(event()))).build())
                .thenReturn(GetItemResponse.builder().item(Map.of()).build());
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(
                TransactionCanceledException.builder().cancellationReasons(List.of(
                        CancellationReason.builder().code("TransactionConflict").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build())).build());
        var repository = new DynamoDbAuditRepository(client, new AuditTableNames("events", "coordination"));
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                UUID.fromString("00000000-0000-0000-0000-000000000001"), 2, NOW.plusSeconds(60));
        var policy = new AuditBackoffPolicy(java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC), () -> 0.0);

        assertEquals(AuditRepository.UpdateOutcome.NOT_ELIGIBLE, repository.deliver(claim, NOW, policy));
        ArgumentCaptor<UpdateItemRequest> update = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(client).updateItem(update.capture());
        assertEquals("RETRY_WAIT", update.getValue().expressionAttributeValues().get(":retryWait").s());
        assertEquals("TransactionConflict", update.getValue().expressionAttributeValues().get(":error").s());
        assertEquals(Long.toString(NOW.plusMillis(2500).toEpochMilli()),
                update.getValue().expressionAttributeValues().get(":retryAt").n());
        assertTrue(update.getValue().conditionExpression().contains("#epoch = :epoch"));
        assertTrue(update.getValue().conditionExpression().contains("#lease > :now"));
    }

    @Test
    void unknownCancellationReasonIsHeldAndDoesNotScheduleRetry() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(DynamoDbAuditMapper.outboxItem(outbox(event(), 5))).build())
                .thenReturn(GetItemResponse.builder().item(Map.of()).build());
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(
                TransactionCanceledException.builder().cancellationReasons(List.of(
                        CancellationReason.builder().code("TransactionConflict").build(),
                        CancellationReason.builder().code("FutureUnknownReason").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build())).build());
        var repository = new DynamoDbAuditRepository(client, new AuditTableNames("events", "coordination"));
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                UUID.fromString("00000000-0000-0000-0000-000000000001"), 2, NOW.plusSeconds(60));

        assertEquals(AuditRepository.UpdateOutcome.NOT_ELIGIBLE, repository.deliver(claim, NOW,
                new AuditBackoffPolicy(java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC), () -> 0.5)));
        ArgumentCaptor<UpdateItemRequest> update = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(client).updateItem(update.capture());
        assertEquals("AUDIT_CLASSIFICATION_UNKNOWN", update.getValue().expressionAttributeValues().get(":error").s());
        assertTrue(update.getValue().updateExpression().contains("REMOVE #retryAt"));
        assertFalse(update.getValue().expressionAttributeValues().containsKey(":retryAt"));
    }

    @Test
    void conditionalCancellationIsNotEligibleAndDoesNotWriteRetryState() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(DynamoDbAuditMapper.outboxItem(outbox(event()))).build())
                .thenReturn(GetItemResponse.builder().item(Map.of()).build());
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(
                TransactionCanceledException.builder().cancellationReasons(List.of(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build())).build());
        var repository = new DynamoDbAuditRepository(client, new AuditTableNames("events", "coordination"));
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                UUID.fromString("00000000-0000-0000-0000-000000000001"), 2, NOW.plusSeconds(60));

        assertEquals(AuditRepository.UpdateOutcome.NOT_ELIGIBLE, repository.deliver(claim, NOW,
                new AuditBackoffPolicy(java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC), () -> 0.5)));
        verify(client, never()).updateItem(any(UpdateItemRequest.class));
    }

    @Test
    void fifthConfirmedTemporaryFailureBecomesFailedWithoutRetryTimestamp() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(DynamoDbAuditMapper.outboxItem(outbox(event(), 5))).build())
                .thenReturn(GetItemResponse.builder().item(Map.of()).build());
        when(client.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(
                TransactionCanceledException.builder().cancellationReasons(List.of(
                        CancellationReason.builder().code("TransactionConflict").build(),
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("None").build())).build());
        var repository = new DynamoDbAuditRepository(client, new AuditTableNames("events", "coordination"));
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                UUID.fromString("00000000-0000-0000-0000-000000000001"), 2, NOW.plusSeconds(60));

        assertEquals(AuditRepository.UpdateOutcome.NOT_ELIGIBLE, repository.deliver(claim, NOW,
                new AuditBackoffPolicy(java.time.Clock.fixed(NOW, java.time.ZoneOffset.UTC), () -> 0.5)));
        ArgumentCaptor<UpdateItemRequest> update = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(client).updateItem(update.capture());
        assertEquals("FAILED", update.getValue().expressionAttributeValues().get(":failed").s());
        assertTrue(update.getValue().updateExpression().contains("REMOVE #retryAt"));
        assertFalse(update.getValue().expressionAttributeValues().containsKey(":retryAt"));
    }

    private static AuditEvent event() {
        return AuditEventHashV1.withHash(new AuditEvent("event", "user", 1,
                "OPERATION_CREATED", "INFO", null, null, null, null, "operation", null,
                "correlation", NOW, 1, AuditEventHashV1.payloadV1("operation", "correlation"), null, null));
    }

    private static AuditOutbox outbox(AuditEvent event) {
        return outbox(event, 0);
    }

    private static AuditOutbox outbox(AuditEvent event, int attempts) {
        return new AuditOutbox(event.eventId(), event.userId(), event.sequence(), event.eventType(),
                event.severity(), event.timestamp(), event.schemaVersion(), event.payload(),
                AuditOutboxStatus.PROCESSING, attempts, null, "00000000-0000-0000-0000-000000000001",
                2, NOW.plusSeconds(60), null, NOW,
                new AuditEventSnapshot(1, event), "DELIVERY");
    }
}
