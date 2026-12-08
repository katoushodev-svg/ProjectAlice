package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.application.SystemAuditEventHashV1;
import com.projectalice.backend.audit.domain.AuditEventType;
import com.projectalice.backend.audit.domain.AuditScope;
import com.projectalice.backend.audit.infrastructure.AuditTableNames;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.GetItemRequest;
import software.amazon.awssdk.services.dynamodb.model.GetItemResponse;

class DynamoDbAuditActionFactoryTest {
    @Test
    void systemSecurityTransactionBuildsSequenceReservationAndOutboxActionsWithoutUserId() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().item(Map.of()).build());
        var factory = new DynamoDbAuditActionFactory(client, new AuditTableNames("events", "coordination"));
        var transaction = factory.securityTransaction(AuditScope.SYSTEM, null,
                "SECURITY_AUTHENTICATION_REJECTED",
                "{\"reasonCode\":\"SECURITY_AUTHENTICATION_4010\",\"occurredAt\":\"2026-11-29T00:00:00.000000000Z\"}",
                Instant.parse("2026-11-29T00:00:00Z"), java.util.List.of());
        assertEquals(3, transaction.actions().size());
        assertEquals("SYSTEM#SECURITY#AUDIT#SEQUENCE", transaction.actions().get(0).put().item().get("pk").s());
        assertTrue(transaction.actions().get(1).put().item().get("pk").s().startsWith("SYSTEM#SECURITY#AUDIT#EVENT_ID#"));
        var outbox = transaction.actions().get(2).put().item();
        assertFalse(outbox.containsKey("userId"));
        assertEquals("SYSTEM", outbox.get("scopeType").s());
        assertEquals(SystemAuditEventHashV1.VERSION, outbox.get("hashVersion").s());
        assertEquals(transaction.event().eventHash(), outbox.get("eventHash").s());
        assertEquals(SystemAuditEventHashV1.Verification.VALID, SystemAuditEventHashV1.verify(transaction.event()));
    }

    @Test
    void outboxSnapshotPreservesEverySourceValueThroughMapper() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        Map<String, AttributeValue> sequenceItem = new java.util.HashMap<>(DynamoDbAuditKeys.sequenceKey("user"));
        sequenceItem.put("userId", DynamoDbAuditKeys.s("user"));
        sequenceItem.put("lastSequence", DynamoDbAuditKeys.n(0));
        sequenceItem.put("version", DynamoDbAuditKeys.n(1));
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder()
                .item(sequenceItem).build());
        var factory = new DynamoDbAuditActionFactory(client, new AuditTableNames("events", "coordination"));
        var actions = factory.actions("user", "operation", "correlation", AuditEventType.OPERATION_CREATED,
                Instant.parse("2026-11-29T00:00:00Z"));
        var outboxItem = actions.get(1).put().item();
        assertEquals(DynamoDbAuditKeys.s("DELIVERY"), outboxItem.get("claimPurpose"));
        var restored = DynamoDbAuditMapper.toOutbox(outboxItem);
        var event = restored.eventSnapshot().event();

        assertEquals("operation", event.operationId());
        assertEquals("correlation", event.correlationId());
        assertEquals("INFO", event.severity());
        assertEquals(outboxItem.get("payload").s(), event.payload());
        assertEquals(AuditEventHashV1.VERSION, event.hashVersion());
        assertEquals(AuditEventHashV1.Verification.VALID, AuditEventHashV1.verify(event));
        var eventFields = outboxItem.get("eventSnapshot").m();
        assertEquals(event.eventHash(), eventFields.get("eventHash").s());
        assertEquals(event.hashVersion(), eventFields.get("hashVersion").s());
        assertEquals(AttributeValue.builder().nul(true).build(),
                outboxItem.get("eventSnapshot").m().get("actorId"));
        assertEquals(outboxItem.get("severity"), outboxItem.get("eventSnapshot").m().get("severity"));
        assertEquals(outboxItem.get("payload"), outboxItem.get("eventSnapshot").m().get("payload"));
    }
}
