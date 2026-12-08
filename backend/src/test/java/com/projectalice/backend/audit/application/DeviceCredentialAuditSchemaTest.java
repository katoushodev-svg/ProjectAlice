package com.projectalice.backend.audit.application;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditScope;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeviceCredentialAuditSchemaTest {
    @Test void rotatedCredentialHasClosedContentFreeUserPayload() {
        Instant now = Instant.parse("2026-12-06T01:02:03.123456789Z");
        var event = new AuditEvent(UUID.randomUUID().toString(), UUID.randomUUID().toString(), 1,
                "SECURITY_CREDENTIAL_ROTATED", "INFO", null, null, null, null, null, null, null,
                now, 1, "{\"credentialId\":\"device-ref\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}",
                null, null, AuditScope.USER, 1);
        assertEquals(SystemAuditEventHashV1.Verification.VALID,
                SystemAuditEventHashV1.verify(SystemAuditEventHashV1.withHash(event)));
        var invalid = new AuditEvent(event.eventId(), event.userId(), event.sequence(), event.eventType(),
                event.severity(), event.actorType(), event.actorId(), event.targetType(), event.targetId(),
                event.operationId(), event.recoveryId(), event.correlationId(), event.timestamp(), event.schemaVersion(),
                "{\"credentialId\":\"device-ref\",\"token\":\"must-not-be-audit\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}",
                null, null, AuditScope.USER, 1);
        assertThrows(IllegalArgumentException.class, () -> SystemAuditEventHashV1.withHash(invalid));
    }
}
