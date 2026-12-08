package com.projectalice.backend.audit.application;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditScope;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SystemAuditEventHashV1Test {
    private static final Instant AT = Instant.parse("2026-12-06T01:02:03.123456789Z");

    @Test void systemScopeCanonicalHashIsStableAndBindsScopeSequenceAndPayload() {
        AuditEvent unhashed = event(AuditScope.SYSTEM, null, "SECURITY_AUTHENTICATION_REJECTED",
                "{\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\",\"reasonCode\":\"SECURITY_AUTHENTICATION_4010\"}");
        AuditEvent hashed = SystemAuditEventHashV1.withHash(unhashed);
        AuditEvent reordered = SystemAuditEventHashV1.withHash(event(AuditScope.SYSTEM, null,
                "SECURITY_AUTHENTICATION_REJECTED",
                "{\"reasonCode\":\"SECURITY_AUTHENTICATION_4010\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}"));
        assertEquals(SystemAuditEventHashV1.VERSION, hashed.hashVersion());
        assertTrue(SystemAuditEventHashV1.canonicalJson(hashed).contains("\"userId\":null"));
        assertEquals(SystemAuditEventHashV1.Verification.VALID, SystemAuditEventHashV1.verify(hashed));
        assertEquals(hashed.eventHash(), reordered.eventHash());
        assertEquals(SystemAuditEventHashV1.canonicalJson(hashed), SystemAuditEventHashV1.canonicalJson(hashed));
        assertEquals(SystemAuditEventHashV1.Verification.MISMATCH,
                SystemAuditEventHashV1.verify(copy(hashed, "SYSTEM#SECURITY#AUDIT#EVENT#event", null,
                        hashed.sequence(), hashed.payload(), hashed.scope())));
        assertEquals(SystemAuditEventHashV1.Verification.MISMATCH,
                SystemAuditEventHashV1.verify(copy(hashed, hashed.eventId(), null, 2, hashed.payload(), hashed.scope())));
        assertEquals(SystemAuditEventHashV1.Verification.MISMATCH,
                SystemAuditEventHashV1.verify(copy(hashed, hashed.eventId(), null, 1,
                        "{\"reasonCode\":\"SECURITY_AUTHORITY_5030\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}", hashed.scope())));
    }

    @Test void userSecurityHashBindsUserAndRejectsScopeConfusion() {
        String user = UUID.randomUUID().toString();
        AuditEvent hashed = SystemAuditEventHashV1.withHash(event(AuditScope.USER, user,
                "SECURITY_SESSION_ISSUED", "{\"sessionId\":\"s1\",\"credentialId\":\"c1\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}"));
        assertEquals(SystemAuditEventHashV1.Verification.VALID, SystemAuditEventHashV1.verify(hashed));
        AuditEvent systemWorker = SystemAuditEventHashV1.withHash(event(AuditScope.SYSTEM, null,
                "SECURITY_WORKER_ACTION", "{\"workerType\":\"AUDIT\",\"action\":\"CAPABILITY_CHECK\",\"result\":\"DENIED\",\"reasonCode\":\"SECURITY_AUTHORIZATION_4030\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}"));
        AuditEvent userWorker = SystemAuditEventHashV1.withHash(event(AuditScope.USER, user,
                "SECURITY_WORKER_ACTION", "{\"workerType\":\"AUDIT\",\"action\":\"CAPABILITY_CHECK\",\"result\":\"DENIED\",\"reasonCode\":\"SECURITY_AUTHORIZATION_4030\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}"));
        assertNotEquals(systemWorker.eventHash(), userWorker.eventHash());
        assertThrows(IllegalArgumentException.class, () -> new AuditEvent("e", user, 1,
                "SECURITY_SESSION_ISSUED", "INFO", null, null, null, null, null, null, null,
                AT, 1, hashed.payload(), hashed.eventHash(), hashed.hashVersion(), AuditScope.SYSTEM, 1));
        assertThrows(IllegalArgumentException.class, () -> SystemAuditEventHashV1.withHash(event(AuditScope.SYSTEM,
                null, "SECURITY_AUTHENTICATION_REJECTED", "{\"reasonCode\":\"bad\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}")));
    }

    @Test void unsupportedVersionsAndMalformedDuplicatePayloadAreRejected() {
        AuditEvent hashed = SystemAuditEventHashV1.withHash(event(AuditScope.SYSTEM, null,
                "SECURITY_RECOVERY_FAILED", "{\"reasonCode\":\"RECOVERY\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}"));
        AuditEvent unsupported = new AuditEvent(hashed.eventId(), null, hashed.sequence(), hashed.eventType(),
                hashed.severity(), hashed.actorType(), hashed.actorId(), hashed.targetType(), hashed.targetId(),
                hashed.operationId(), hashed.recoveryId(), hashed.correlationId(), hashed.timestamp(),
                hashed.schemaVersion(), hashed.payload(), hashed.eventHash(), "SYSTEM_SHA256_V2", hashed.scope(), 1);
        assertEquals(SystemAuditEventHashV1.Verification.UNSUPPORTED_VERSION, SystemAuditEventHashV1.verify(unsupported));
        assertThrows(IllegalArgumentException.class, () -> SystemAuditEventHashV1.withHash(event(AuditScope.SYSTEM,
                null, "SECURITY_AUTHENTICATION_REJECTED", "{\"reasonCode\":\"RECOVERY\",\"reasonCode\":\"RECOVERY\",\"occurredAt\":\"2026-12-06T01:02:03.123456789Z\"}")));
    }

    private static AuditEvent event(AuditScope scope, String user, String type, String payload) {
        return new AuditEvent("event", user, 1, type, "INFO", null, null, null, null, null,
                null, null, AT, 1, payload, null, null, scope, 1);
    }
    private static AuditEvent copy(AuditEvent e, String id, String user, long sequence, String payload, AuditScope scope) {
        return new AuditEvent(id, user, sequence, e.eventType(), e.severity(), e.actorType(), e.actorId(),
                e.targetType(), e.targetId(), e.operationId(), e.recoveryId(), e.correlationId(), e.timestamp(),
                e.schemaVersion(), payload, e.eventHash(), e.hashVersion(), scope, e.payloadVersion());
    }
}
