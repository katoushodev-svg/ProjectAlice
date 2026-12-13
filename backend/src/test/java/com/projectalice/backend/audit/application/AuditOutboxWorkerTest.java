package com.projectalice.backend.audit.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;

import com.projectalice.backend.audit.application.port.AuditRepository;
import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutbox.AuditEventSnapshot;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.application.port.AuditRepository.UpdateOutcome;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditRepository;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuditOutboxWorkerTest {
    @Test
    void unverifiedHashIsHeldAfterClaimAndNeverDelivered() {
        DynamoDbAuditRepository repository = mock(DynamoDbAuditRepository.class);
        UUID workerId = UUID.randomUUID();
        var worker = new AuditOutboxWorker(repository,
                new AuditTableNames("events", "coordination"), workerId, false);
        var event = new com.projectalice.backend.audit.domain.AuditEvent("event", "user", 1,
                "OPERATION_CREATED", "INFO", null, null, null, null, "op", null, "corr",
                Instant.EPOCH, 1, AuditEventHashV1.payloadV1("op", "corr"), null, null);
        var outbox = new com.projectalice.backend.audit.domain.AuditOutbox("event", "user", 1,
                "OPERATION_CREATED", "INFO", Instant.EPOCH, 1, event.payload(),
                com.projectalice.backend.audit.domain.AuditOutboxStatus.PENDING, 0, null, null,
                0, null, null, Instant.EPOCH,
                new com.projectalice.backend.audit.domain.AuditOutbox.AuditEventSnapshot(1, event));

        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                workerId, 1, Instant.EPOCH.plusSeconds(60));
        when(repository.claimInitial(outbox, workerId, Instant.EPOCH))
                .thenReturn(new AuditRepository.UpdateResult<>(UpdateOutcome.APPLIED, claim));
        when(repository.hold(claim, "AUDIT_INTEGRITY_REVIEW_REQUIRED", Instant.EPOCH))
                .thenReturn(UpdateOutcome.APPLIED);

        assertEquals(UpdateOutcome.NOT_ELIGIBLE, worker.processCandidate(outbox, Instant.EPOCH));
        verify(repository, never()).deliver(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void verifiedProductionPathCarriesSuccessfulClaimIntoDelivery() {
        DynamoDbAuditRepository repository = mock(DynamoDbAuditRepository.class);
        UUID workerId = UUID.randomUUID();
        var worker = new AuditOutboxWorker(repository,
                new AuditTableNames("events", "coordination"), workerId, false);
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent("event", "user", 1,
                "OPERATION_CREATED", "INFO", null, null, null, null, "op", null, "corr",
                Instant.EPOCH, 1, AuditEventHashV1.payloadV1("op", "corr"), null, null));
        AuditOutbox candidate = new AuditOutbox("event", "user", 1, "OPERATION_CREATED", "INFO",
                Instant.EPOCH, 1, event.payload(), AuditOutboxStatus.PENDING, 0, null, null, 0,
                null, null, Instant.EPOCH, new AuditEventSnapshot(1, event));
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                workerId, 1, Instant.EPOCH.plusSeconds(60));
        when(repository.claimInitial(candidate, workerId, Instant.EPOCH))
                .thenReturn(new AuditRepository.UpdateResult<>(UpdateOutcome.APPLIED, claim));
        when(repository.deliver(org.mockito.ArgumentMatchers.eq(claim), org.mockito.ArgumentMatchers.eq(Instant.EPOCH),
                org.mockito.ArgumentMatchers.any(AuditBackoffPolicy.class))).thenReturn(UpdateOutcome.APPLIED);

        assertEquals(UpdateOutcome.APPLIED, worker.processCandidate(candidate, Instant.EPOCH));
        org.mockito.Mockito.verify(repository).deliver(org.mockito.ArgumentMatchers.eq(claim),
                org.mockito.ArgumentMatchers.eq(Instant.EPOCH),
                org.mockito.ArgumentMatchers.any(AuditBackoffPolicy.class));
    }

    @Test
    void retryWaitUsesRetryClaimAndCarriesItsClaimIntoDelivery() {
        DynamoDbAuditRepository repository = mock(DynamoDbAuditRepository.class);
        UUID workerId = UUID.randomUUID();
        Instant now = Instant.parse("2026-11-29T12:00:00Z");
        var worker = new AuditOutboxWorker(repository, new AuditTableNames("events", "coordination"), workerId, false,
                new AuditBackoffPolicy(java.time.Clock.fixed(now, java.time.ZoneOffset.UTC), () -> 0.5));
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent("event", "user", 1,
                "OPERATION_CREATED", "INFO", null, null, null, null, "op", null, "corr",
                now, 1, AuditEventHashV1.payloadV1("op", "corr"), null, null));
        AuditOutbox candidate = new AuditOutbox("event", "user", 1, "OPERATION_CREATED", "INFO", now, 1,
                event.payload(), AuditOutboxStatus.RETRY_WAIT, 1, now, "old-owner", 1,
                now.minusSeconds(1), "ThrottlingError", now, new AuditEventSnapshot(1, event), "DELIVERY");
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"), workerId,
                2, now.plusSeconds(60));
        when(repository.claimRetry(candidate, workerId, now))
                .thenReturn(new AuditRepository.UpdateResult<>(UpdateOutcome.APPLIED, claim));
        when(repository.deliver(org.mockito.ArgumentMatchers.eq(claim), org.mockito.ArgumentMatchers.eq(now),
                org.mockito.ArgumentMatchers.any(AuditBackoffPolicy.class))).thenReturn(UpdateOutcome.APPLIED);

        assertEquals(UpdateOutcome.APPLIED, worker.processCandidate(candidate, now));
        org.mockito.Mockito.verify(repository).claimRetry(candidate, workerId, now);
        org.mockito.Mockito.verify(repository).deliver(org.mockito.ArgumentMatchers.eq(claim),
                org.mockito.ArgumentMatchers.eq(now), org.mockito.ArgumentMatchers.any(AuditBackoffPolicy.class));
    }

    @Test
    void invalidPayloadIsMarkedFailedWithoutDelivery() {
        DynamoDbAuditRepository repository = mock(DynamoDbAuditRepository.class);
        UUID workerId = UUID.randomUUID();
        Instant now = Instant.EPOCH;
        var worker = new AuditOutboxWorker(repository, new AuditTableNames("events", "coordination"), workerId, false);
        var invalid = new AuditEvent("event", "user", 1, "OPERATION_CREATED", "INFO", null, null, null, null,
                "op", null, "corr", now, 1, "not-json", "0".repeat(64), AuditEventHashV1.VERSION);
        var outbox = new AuditOutbox("event", "user", 1, "OPERATION_CREATED", "INFO", now, 1,
                invalid.payload(), AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, now,
                new AuditEventSnapshot(1, invalid));
        var claim = new AuditRepository.Claim(new AuditRepository.OutboxRef("user", 1, "event"),
                workerId, 1, now.plusSeconds(60));
        when(repository.claimInitial(outbox, workerId, now))
                .thenReturn(new AuditRepository.UpdateResult<>(UpdateOutcome.APPLIED, claim));
        when(repository.markFailed(claim, "INVALID_EVENT", now)).thenReturn(UpdateOutcome.APPLIED);

        assertEquals(UpdateOutcome.NOT_ELIGIBLE, worker.processCandidate(outbox, now));
        org.mockito.Mockito.verify(repository).markFailed(claim, "INVALID_EVENT", now);
        verify(repository, never()).deliver(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void fencedExpiredOutboxWithAbsentEventAndPreviousCursorIsAuthorizedForDelivery() {
        DynamoDbAuditRepository repository = mock(DynamoDbAuditRepository.class);
        UUID workerId = UUID.randomUUID();
        Instant now = Instant.parse("2026-11-29T12:00:00Z");
        var worker = new AuditOutboxWorker(repository, new AuditTableNames("events", "coordination"), workerId, false);
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent("event", "user", 1,
                "OPERATION_CREATED", "INFO", null, null, null, null, "op", null, "corr",
                now, 1, AuditEventHashV1.payloadV1("op", "corr"), null, null));
        var snapshot = new AuditEventSnapshot(1, event);
        AuditOutbox candidate = new AuditOutbox("event", "user", 1, "OPERATION_CREATED", "INFO", now, 1,
                event.payload(), AuditOutboxStatus.PROCESSING, 5, null, "old-owner", 7,
                now.minusSeconds(1), "AUDIT_TRANSACTION_RESULT_UNKNOWN", now, snapshot, "DELIVERY");
        var reconciliation = new AuditRepository.ReconciliationClaim(
                new AuditRepository.OutboxRef("user", 1, "event"), workerId, 8, now.plusSeconds(60));
        var fencedOutbox = new AuditOutbox("event", "user", 1, "OPERATION_CREATED", "INFO", now, 1,
                event.payload(), AuditOutboxStatus.PROCESSING, 5, null, workerId.toString(), 8,
                now.plusSeconds(60), "AUDIT_TRANSACTION_RESULT_UNKNOWN", now, snapshot, "RECONCILIATION");
        var delivery = new AuditRepository.Claim(reconciliation.ref(), workerId, 8, now.plusSeconds(60));
        when(repository.reclaimExpiredForReconciliation(candidate, workerId, now))
                .thenReturn(new AuditRepository.UpdateResult<>(UpdateOutcome.APPLIED, reconciliation));
        when(repository.readReconciliation(reconciliation.ref(), now)).thenReturn(
                new com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditReconciliationReader.Snapshot(
                        Optional.empty(), Optional.of(fencedOutbox), Optional.empty()));
        when(repository.authorizeReconciledDelivery(reconciliation, now, now))
                .thenReturn(new AuditRepository.UpdateResult<>(UpdateOutcome.APPLIED, delivery));
        when(repository.deliver(org.mockito.ArgumentMatchers.eq(delivery), org.mockito.ArgumentMatchers.eq(now),
                org.mockito.ArgumentMatchers.any(AuditBackoffPolicy.class))).thenReturn(UpdateOutcome.APPLIED);

        assertEquals(UpdateOutcome.APPLIED, worker.processCandidate(candidate, now));
        org.mockito.Mockito.verify(repository).authorizeReconciledDelivery(reconciliation, now, now);
        org.mockito.Mockito.verify(repository).deliver(org.mockito.ArgumentMatchers.eq(delivery),
                org.mockito.ArgumentMatchers.eq(now), org.mockito.ArgumentMatchers.any(AuditBackoffPolicy.class));
    }

    @Test
    void fencedReconciliationWithUnexpectedCursorStaysHeld() {
        DynamoDbAuditRepository repository = mock(DynamoDbAuditRepository.class);
        UUID workerId = UUID.randomUUID();
        Instant now = Instant.EPOCH.plusSeconds(120);
        var worker = new AuditOutboxWorker(repository, new AuditTableNames("events", "coordination"), workerId, false);
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent("event", "user", 2,
                "OPERATION_CREATED", "INFO", null, null, null, null, "op", null, "corr",
                now, 1, AuditEventHashV1.payloadV1("op", "corr"), null, null));
        var snapshot = new AuditEventSnapshot(1, event);
        AuditOutbox candidate = new AuditOutbox("event", "user", 2, "OPERATION_CREATED", "INFO", now, 1,
                event.payload(), AuditOutboxStatus.PROCESSING, 5, null, "old-owner", 7,
                now.minusSeconds(1), "AUDIT_TRANSACTION_RESULT_UNKNOWN", now, snapshot, "DELIVERY");
        var reconciliation = new AuditRepository.ReconciliationClaim(
                new AuditRepository.OutboxRef("user", 2, "event"), workerId, 8, now.plusSeconds(60));
        var fencedOutbox = new AuditOutbox("event", "user", 2, "OPERATION_CREATED", "INFO", now, 1,
                event.payload(), AuditOutboxStatus.PROCESSING, 5, null, workerId.toString(), 8,
                now.plusSeconds(60), "AUDIT_TRANSACTION_RESULT_UNKNOWN", now, snapshot, "RECONCILIATION");
        when(repository.reclaimExpiredForReconciliation(candidate, workerId, now))
                .thenReturn(new AuditRepository.UpdateResult<>(UpdateOutcome.APPLIED, reconciliation));
        when(repository.readReconciliation(reconciliation.ref(), now)).thenReturn(
                new com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditReconciliationReader.Snapshot(
                        Optional.empty(), Optional.of(fencedOutbox), Optional.of(
                                new com.projectalice.backend.audit.domain.AuditDeliveryCursor("user", 0, 1))));
        when(repository.findOutboxForSequence("user", 1)).thenReturn(Optional.empty());
        when(repository.holdReconciliation(reconciliation, "AUDIT_INTEGRITY_REVIEW_REQUIRED", now))
                .thenReturn(UpdateOutcome.APPLIED);

        assertEquals(UpdateOutcome.NOT_ELIGIBLE, worker.processCandidate(candidate, now));
        org.mockito.Mockito.verify(repository).holdReconciliation(reconciliation,
                "AUDIT_INTEGRITY_REVIEW_REQUIRED", now);
        verifyNoInteractionsAfterHold(repository);
    }

    private static void verifyNoInteractionsAfterHold(DynamoDbAuditRepository repository) {
        org.mockito.Mockito.verify(repository, never()).authorizeReconciledDelivery(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }
}
