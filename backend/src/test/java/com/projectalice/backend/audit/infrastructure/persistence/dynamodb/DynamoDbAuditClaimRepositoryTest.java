package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.projectalice.backend.audit.application.port.AuditRepository;
import com.projectalice.backend.audit.application.port.AuditRepository.Claim;
import com.projectalice.backend.audit.application.port.AuditRepository.UpdateOutcome;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;
import software.amazon.awssdk.services.dynamodb.model.UpdateItemRequest;

class DynamoDbAuditClaimRepositoryTest {
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final UUID WORKER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private DynamoDbClient client;
    private DynamoDbAuditRepository repository;

    @BeforeEach
    void setUp() {
        client = mock(DynamoDbClient.class);
        repository = new DynamoDbAuditRepository(client, new AuditTableNames("events", "coordination"));
        lenient().when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder()
            .item(Map.of("pk", DynamoDbAuditKeys.s("existing"),
                    "claimPurpose", DynamoDbAuditKeys.s("DELIVERY"))).build());
    }

    @Test
    void initialClaimAtomicallyFencesAndKeepsAttemptCount() {
        var result = repository.claimInitial(outbox(AuditOutboxStatus.PENDING, 0, 0, null, null, null, null), WORKER, NOW);
        assertEquals(UpdateOutcome.APPLIED, result.outcome());
        assertEquals(1, result.value().epoch());
        assertEquals(NOW.plusSeconds(60), result.value().leaseExpiresAt());
        UpdateItemRequest request = request();
        assertEquals(DynamoDbAuditKeys.outboxKey("user", 1, "event"), request.key());
        assertEquals("coordination", request.tableName());
        assertTrue(request.conditionExpression().contains("attribute_exists(#pk)"));
        assertTrue(request.conditionExpression().contains("#status = :status"));
        assertTrue(request.conditionExpression().contains("#epoch = :oldEpoch"));
        assertTrue(request.conditionExpression().contains("#attempt = :attempt"));
        assertTrue(request.conditionExpression().contains("attribute_not_exists(#owner)"));
        assertTrue(request.conditionExpression().contains("attribute_not_exists(#lease)"));
        assertEquals("PENDING", request.expressionAttributeValues().get(":status").s());
        assertEquals("0", request.expressionAttributeValues().get(":attempt").n());
        assertEquals("1", request.expressionAttributeValues().get(":epoch").n());
        assertTrue(request.conditionExpression().contains("#purpose = :oldPurpose"));
        assertEquals("DELIVERY", request.expressionAttributeValues().get(":oldPurpose").s());
        assertEquals("DELIVERY", request.expressionAttributeValues().get(":purpose").s());
        assertTrue(request.updateExpression().contains("#purpose = :purpose"));
        assertFalse(request.updateExpression().contains("#attempt"));
    }

    @Test
    void invalidInitialObservationsDoNotWrite() {
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.claimInitial(
                outbox(AuditOutboxStatus.PENDING, 1, 0, null, null, null, null), WORKER, NOW).outcome());
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.claimInitial(
                outbox(AuditOutboxStatus.FAILED, 0, 0, null, null, null, null), WORKER, NOW).outcome());
        verifyNoInteractions(client);
    }

    @Test
    void retryRejectsMissingUnknownAndAllUnapprovedCodesWithoutWriting() {
        for (String code : new String[] {null, "AUDIT_CLASSIFICATION_UNKNOWN",
            "AUDIT_TRANSACTION_RESULT_UNKNOWN", "AUDIT_INTEGRITY_REVIEW_REQUIRED", "UNKNOWN_CODE"}) {
            assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.claimRetry(
                    outbox(AuditOutboxStatus.RETRY_WAIT, 0, 1, null, null, code, NOW), WORKER, NOW).outcome());
        }
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.claimRetry(
                outbox(AuditOutboxStatus.RETRY_WAIT, 5, 1, null, null, "ThrottlingError", null), WORKER, NOW).outcome());
        verifyNoInteractions(client);
    }

    @Test
    void retryClaimIncrementsEpochAndAttemptAtomicallyForKnownTemporaryFailure() {
        var observed = outbox(AuditOutboxStatus.RETRY_WAIT, 4, 7, null, null, "ThrottlingError", NOW);
        var result = repository.claimRetry(observed, WORKER, NOW);
        assertEquals(UpdateOutcome.APPLIED, result.outcome());
        assertEquals(8, result.value().epoch());
        UpdateItemRequest request = request();
        assertEquals("4", request.expressionAttributeValues().get(":attempt").n());
        assertEquals("5", request.expressionAttributeValues().get(":nextAttempt").n());
        assertTrue(request.conditionExpression().contains("#attempt < :maxAttempts"));
        assertTrue(request.conditionExpression().contains("#retryAt <= :now"));
        assertTrue(request.updateExpression().contains("#attempt = :nextAttempt"));
        assertEquals("DELIVERY", request.expressionAttributeValues().get(":purpose").s());
    }

    @Test
    void expiredReclaimIsReconciliationOnlyAndDoesNotConsumeSixthRetry() {
        var result = repository.reclaimExpiredForReconciliation(
                outbox(AuditOutboxStatus.PROCESSING, 5, 7, "old-owner", NOW, null, null), WORKER, NOW);
        assertEquals(UpdateOutcome.APPLIED, result.outcome());
        assertEquals(8, result.value().epoch());
        assertInstanceOf(AuditRepository.ReconciliationClaim.class, result.value());
        UpdateItemRequest request = request();
        assertTrue(request.conditionExpression().contains("#owner = :oldOwner"));
        assertTrue(request.conditionExpression().contains("#epoch = :oldEpoch"));
        assertTrue(request.conditionExpression().contains("#lease = :oldLease"));
        assertTrue(request.conditionExpression().contains("#lease <= :now"));
        assertEquals("5", request.expressionAttributeValues().get(":attempt").n());
        assertEquals("old-owner", request.expressionAttributeValues().get(":oldOwner").s());
        assertEquals("RECONCILIATION", request.expressionAttributeValues().get(":purpose").s());
        assertTrue(request.conditionExpression().contains("#purpose = :oldPurpose"));
        assertEquals("DELIVERY", request.expressionAttributeValues().get(":oldPurpose").s());
        assertFalse(request.updateExpression().contains("#attempt"));
    }

    @Test
    void heldRetryWaitCanBeFencedForReconciliationWithoutRetryEligibility() {
        var observed = outbox(AuditOutboxStatus.RETRY_WAIT, 5, 9, "old-owner", NOW.plusSeconds(20),
                "AUDIT_TRANSACTION_RESULT_UNKNOWN", null);
        var result = repository.reclaimExpiredForReconciliation(observed, WORKER, NOW);
        assertEquals(UpdateOutcome.APPLIED, result.outcome());
        assertEquals(10, result.value().epoch());
        var request = request();
        assertTrue(request.conditionExpression().contains("#status = :status"));
        assertTrue(request.conditionExpression().contains("#error = :error"));
        assertTrue(request.conditionExpression().contains("attribute_not_exists(#retryAt)"));
        assertFalse(request.conditionExpression().contains("#lease <= :now"));
        assertFalse(request.updateExpression().contains("#attempt"));
        assertEquals("RECONCILIATION", request.expressionAttributeValues().get(":purpose").s());
    }

    @Test
    void observedPurposeIsStronglyReadAndCheckedForBothPriorPurposes() {
        for (String purpose : new String[] {"DELIVERY", "RECONCILIATION"}) {
            clearInvocations(client);
            when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(Map.of(
                    "pk", DynamoDbAuditKeys.s("existing"), "claimPurpose", DynamoDbAuditKeys.s(purpose))).build());
            assertEquals(UpdateOutcome.APPLIED, repository.reclaimExpiredForReconciliation(
                    outbox(AuditOutboxStatus.PROCESSING, 5, 7, "old", NOW, null, null), WORKER, NOW).outcome());
            var read = ArgumentCaptor.forClass(GetItemRequest.class);
            verify(client).getItem(read.capture());
            assertTrue(read.getValue().consistentRead());
            var request = request();
            assertTrue(request.conditionExpression().contains("#purpose = :oldPurpose"));
            assertEquals(purpose, request.expressionAttributeValues().get(":oldPurpose").s());
            assertEquals("RECONCILIATION", request.expressionAttributeValues().get(":purpose").s());
        }
    }

    @Test
    void unknownOrMalformedPurposeAndMissingItemCannotBeClaimed() {
        var observed = outbox(AuditOutboxStatus.PROCESSING, 0, 1, "old", NOW, null, null);
        for (var item : java.util.List.of(
                Map.of("pk", DynamoDbAuditKeys.s("existing"), "claimPurpose", DynamoDbAuditKeys.s("UNKNOWN")),
                Map.of("pk", DynamoDbAuditKeys.s("existing"), "claimPurpose", DynamoDbAuditKeys.n(1)),
                Map.<String, software.amazon.awssdk.services.dynamodb.model.AttributeValue>of())) {
            when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(item).build());
            assertEquals(UpdateOutcome.NOT_ELIGIBLE,
                    repository.reclaimExpiredForReconciliation(observed, WORKER, NOW).outcome());
        }
        verify(client, never()).updateItem(any(UpdateItemRequest.class));
    }

    @Test
    void activeLeaseCannotBeReclaimed() {
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.reclaimExpiredForReconciliation(
                outbox(AuditOutboxStatus.PROCESSING, 0, 1, "old", NOW.plusMillis(1), null, null), WORKER, NOW).outcome());
        verifyNoInteractions(client);
    }

    @Test
    void heartbeatChecksOwnerEpochAndObservedUnexpiredLease() {
        Claim claim = new Claim(new AuditRepository.OutboxRef("user", 1, "event"), WORKER, 3, NOW.plusSeconds(40));
        var result = repository.heartbeat(claim, NOW);
        assertEquals(UpdateOutcome.APPLIED, result.outcome());
        assertEquals(NOW.plusSeconds(60), result.value().leaseExpiresAt());
        UpdateItemRequest request = request();
        assertTrue(request.conditionExpression().contains("#status = :processing AND #owner = :owner AND #epoch = :epoch"));
        assertTrue(request.conditionExpression().contains("#lease = :oldLease AND #lease > :now"));
        assertTrue(request.conditionExpression().contains("#purpose = :purpose"));
        assertEquals("DELIVERY", request.expressionAttributeValues().get(":purpose").s());
        assertFalse(request.updateExpression().contains("#epoch"));
        assertFalse(request.updateExpression().contains("#attempt"));
    }

    @Test
    void heartbeatNeverShortensOrResurrectsLease() {
        var ref = new AuditRepository.OutboxRef("user", 1, "event");
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.heartbeat(new Claim(ref, WORKER, 1, NOW), NOW).outcome());
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.heartbeat(new Claim(ref, WORKER, 1, NOW.plusSeconds(60)), NOW).outcome());
        verifyNoInteractions(client);
    }

    @Test
    void conditionalFailureAndSdkFailureAreNotAssumedToBeUncommitted() {
        when(client.updateItem(any(UpdateItemRequest.class)))
                .thenThrow(ConditionalCheckFailedException.builder().message("condition").build())
                .thenThrow(SdkClientException.builder().message("timeout").build());
        var observed = outbox(AuditOutboxStatus.PENDING, 0, 0, null, null, null, null);
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.claimInitial(observed, WORKER, NOW).outcome());
        assertEquals(UpdateOutcome.OUTCOME_UNKNOWN, repository.claimInitial(observed, WORKER, NOW).outcome());
    }

    @Test
    void missingPurposeCannotBeUsedForNormalDeliveryClaim() {
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(Map.of(
                "pk", DynamoDbAuditKeys.s("existing"), "claimPurpose", DynamoDbAuditKeys.s("RECONCILIATION"))).build());
        assertEquals(UpdateOutcome.NOT_ELIGIBLE, repository.claimInitial(
                outbox(AuditOutboxStatus.PENDING, 0, 0, null, null, null, null), WORKER, NOW).outcome());
        verify(client, never()).updateItem(any(UpdateItemRequest.class));
    }

    private UpdateItemRequest request() {
        ArgumentCaptor<UpdateItemRequest> captor = ArgumentCaptor.forClass(UpdateItemRequest.class);
        verify(client).updateItem(captor.capture());
        return captor.getValue();
    }

    private static AuditOutbox outbox(AuditOutboxStatus status, int attempts, long epoch,
            String owner, Instant lease, String code, Instant retryAt) {
        return new AuditOutbox("event", "user", 1, "OPERATION_CREATED", "INFO", NOW, 1,
                "{}", status, attempts, retryAt, owner, epoch, lease, code, NOW);
    }
}
