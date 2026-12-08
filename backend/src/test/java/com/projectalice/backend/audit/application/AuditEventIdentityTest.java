package com.projectalice.backend.audit.application;

import static com.projectalice.backend.audit.application.AuditEventIdentity.Result.IDENTICAL;
import static com.projectalice.backend.audit.application.AuditEventIdentity.Result.MISMATCH;
import static com.projectalice.backend.audit.application.AuditEventIdentity.Result.UNVERIFIABLE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import com.projectalice.backend.audit.domain.AuditEvent;
import com.projectalice.backend.audit.domain.AuditScope;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class AuditEventIdentityTest {
    private static final Instant AT = Instant.parse("2026-10-01T00:00:00.123456789Z");

    private static AuditEvent event() {
        return new AuditEvent("event-1", "user-1", 42, "TYPE", "INFO",
                "SYSTEM", "actor-1", "OPERATION", "target-1", "operation-1",
                "recovery-1", "correlation-1", AT, 1, "{\"a\":1}", "hash-1", "v1");
    }

    @Test
    void independentlySpecifiedEqualValuesAreIdentical() {
        AuditEvent expected = event();
        AuditEvent actual = event();
        assertNotSame(expected, actual);
        assertEquals(IDENTICAL, AuditEventIdentity.compareFullySpecified(expected, actual));
    }

    @Test
    void absentEventIsUnverifiable() {
        assertEquals(UNVERIFIABLE, AuditEventIdentity.compareFullySpecified(null, event()));
        assertEquals(UNVERIFIABLE, AuditEventIdentity.compareFullySpecified(event(), null));
        assertEquals(UNVERIFIABLE, AuditEventIdentity.compareFullySpecified(null, null));
    }

    @Test
    void everyComponentParticipatesInComparison() throws ReflectiveOperationException {
        Map<String, Object> alternatives = Map.ofEntries(
                Map.entry("eventId", "event-2"),
                Map.entry("userId", "user-2"),
                Map.entry("sequence", 43L),
                Map.entry("eventType", "OTHER"),
                Map.entry("severity", "WARN"),
                Map.entry("actorType", "USER"),
                Map.entry("actorId", "actor-2"),
                Map.entry("targetType", "OTHER"),
                Map.entry("targetId", "target-2"),
                Map.entry("operationId", "operation-2"),
                Map.entry("recoveryId", "recovery-2"),
                Map.entry("correlationId", "correlation-2"),
                Map.entry("timestamp", AT.plusNanos(1)),
                Map.entry("schemaVersion", 2),
                Map.entry("payloadVersion", 1),
                Map.entry("payload", "{ \"a\": 1 }"),
                Map.entry("eventHash", "hash-2"),
                Map.entry("hashVersion", "v2"));
        Set<String> components = Arrays.stream(AuditEvent.class.getRecordComponents())
                .map(RecordComponent::getName).collect(Collectors.toSet());
        components.remove("scope"); // Scope changes also require changing the USER/SYSTEM userId invariant.
        assertEquals(components, alternatives.keySet());
        for (var entry : alternatives.entrySet()) {
            AuditEvent changed = withComponent(event(), entry.getKey(), entry.getValue());
            assertEquals(MISMATCH, AuditEventIdentity.compareFullySpecified(event(), changed), entry.getKey());
            assertEquals(MISMATCH, AuditEventIdentity.compareFullySpecified(changed, event()), entry.getKey());
        }
        AuditEvent userScope = event();
        AuditEvent systemScope = new AuditEvent(userScope.eventId(), null, userScope.sequence(),
                "SECURITY_WORKER_ACTION", userScope.severity(), userScope.actorType(), userScope.actorId(),
                userScope.targetType(), userScope.targetId(), userScope.operationId(), userScope.recoveryId(),
                userScope.correlationId(), userScope.timestamp(), userScope.schemaVersion(), userScope.payload(),
                userScope.eventHash(), userScope.hashVersion(), AuditScope.SYSTEM, userScope.payloadVersion());
        assertEquals(MISMATCH, AuditEventIdentity.compareFullySpecified(userScope, systemScope));
    }

    @Test
    void knownNullableValuesAreComparedWithoutTreatingNullAsUnknown() throws ReflectiveOperationException {
        for (String component : Set.of("severity", "actorType", "actorId", "targetType", "targetId",
                "operationId", "recoveryId", "correlationId", "payload", "eventHash", "hashVersion")) {
            AuditEvent knownNull = withComponent(event(), component, null);
            AuditEvent anotherKnownNull = withComponent(event(), component, null);
            assertEquals(IDENTICAL, AuditEventIdentity.compareFullySpecified(knownNull, anotherKnownNull), component);
            assertEquals(MISMATCH, AuditEventIdentity.compareFullySpecified(event(), knownNull), component);
            assertEquals(MISMATCH, AuditEventIdentity.compareFullySpecified(knownNull, event()), component);
        }
    }

    private static AuditEvent withComponent(AuditEvent original, String name, Object replacement)
            throws ReflectiveOperationException {
        RecordComponent[] components = AuditEvent.class.getRecordComponents();
        Class<?>[] types = new Class<?>[components.length];
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            types[i] = components[i].getType();
            values[i] = components[i].getName().equals(name)
                    ? replacement : components[i].getAccessor().invoke(original);
        }
        return AuditEvent.class.getDeclaredConstructor(types).newInstance(values);
    }
}
