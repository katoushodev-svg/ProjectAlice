package com.projectalice.backend.audit.infrastructure.persistence.dynamodb;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.projectalice.backend.audit.application.AuditEventHashV1;
import com.projectalice.backend.audit.domain.AuditEventType;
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
    void outboxSnapshotPreservesEverySourceValueThroughMapper() {
        DynamoDbClient client = mock(DynamoDbClient.class);
        when(client.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder()
                .item(Map.of("pk", DynamoDbAuditKeys.s("sequence"), "userId", DynamoDbAuditKeys.s("user"),
                        "lastSequence", DynamoDbAuditKeys.n(0), "version", DynamoDbAuditKeys.n(1))).build());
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
