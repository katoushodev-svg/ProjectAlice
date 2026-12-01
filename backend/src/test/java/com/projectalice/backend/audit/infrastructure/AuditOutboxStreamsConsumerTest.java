package com.projectalice.backend.audit.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.application.AuditOutboxWorker;
import com.projectalice.backend.audit.application.port.AuditRepository.UpdateOutcome;
import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditOutbox;
import com.projectalice.backend.audit.domain.AuditOutbox.AuditEventSnapshot;
import com.projectalice.backend.audit.domain.AuditOutboxStatus;
import com.projectalice.backend.audit.infrastructure.persistence.dynamodb.DynamoDbAuditMapper;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

class AuditOutboxStreamsConsumerTest {
    private static final Instant NOW = Instant.parse("2026-11-30T00:00:00Z");

    @Test
    void insertDelegatesToCommonWorkerCandidatePathAndDuplicateRecordIsSafeToReevaluate() {
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        AuditOutboxStreamsConsumer consumer = new AuditOutboxStreamsConsumer(worker);
        Map<String, AttributeValue> image = DynamoDbAuditMapper.outboxItem(outbox());
        when(worker.processCandidate(any(AuditOutbox.class), eq(NOW)))
                .thenReturn(UpdateOutcome.APPLIED, UpdateOutcome.NOT_ELIGIBLE);

        assertEquals(Optional.of(UpdateOutcome.APPLIED), consumer.processRecord("INSERT", image, NOW));
        assertEquals(Optional.of(UpdateOutcome.NOT_ELIGIBLE), consumer.processRecord("INSERT", image, NOW));

        verify(worker, org.mockito.Mockito.times(2)).processCandidate(outbox(), NOW);
    }

    @Test
    void modifyAndRemoveRecordsAreIgnored() {
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        AuditOutboxStreamsConsumer consumer = new AuditOutboxStreamsConsumer(worker);

        assertFalse(consumer.processRecord("MODIFY", DynamoDbAuditMapper.outboxItem(outbox()), NOW).isPresent());
        assertFalse(consumer.processRecord("REMOVE", null, NOW).isPresent());
        verifyNoInteractions(worker);
    }

    @Test
    void unrelatedInsertIsIgnoredAndMalformedOutboxInsertFails() {
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        AuditOutboxStreamsConsumer consumer = new AuditOutboxStreamsConsumer(worker);
        Map<String, AttributeValue> otherItem = Map.of("itemType", s("AUDIT_SEQUENCE_COUNTER"));

        assertFalse(consumer.processRecord("INSERT", otherItem, NOW).isPresent());
        assertThrows(IllegalArgumentException.class, () -> consumer.processRecord("INSERT",
                Map.of("itemType", s("AUDIT_OUTBOX")), NOW));
        verifyNoInteractions(worker);
    }

    @Test
    void workerFailurePropagatesForUpstreamRetryAndDoesNotFallBackToDirectDelivery() {
        AuditOutboxWorker worker = mock(AuditOutboxWorker.class);
        AuditOutboxStreamsConsumer consumer = new AuditOutboxStreamsConsumer(worker);
        Map<String, AttributeValue> image = DynamoDbAuditMapper.outboxItem(outbox());
        when(worker.processCandidate(any(AuditOutbox.class), eq(NOW)))
                .thenThrow(new IllegalStateException("worker failed"));

        assertThrows(IllegalStateException.class, () -> consumer.processRecord("INSERT", image, NOW));
        verify(worker).processCandidate(outbox(), NOW);
    }

    private static AuditOutbox outbox() {
        AuditEvent event = AuditEventHashV1.withHash(new AuditEvent("stream-event", "stream-user", 1,
                "OPERATION_CREATED", "INFO", null, null, null, null, "operation", null, "correlation",
                NOW, 1, AuditEventHashV1.payloadV1("operation", "correlation"), null, null));
        return new AuditOutbox("stream-event", "stream-user", 1, "OPERATION_CREATED", "INFO", NOW, 1,
                event.payload(), AuditOutboxStatus.PENDING, 0, null, null, 0, null, null, NOW,
                new AuditEventSnapshot(AuditEventSnapshot.VERSION_1, event), "DELIVERY");
    }

    private static AttributeValue s(String value) {
        return AttributeValue.builder().s(value).build();
    }
}
