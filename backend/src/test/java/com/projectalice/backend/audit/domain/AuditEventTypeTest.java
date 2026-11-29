package com.projectalice.backend.audit.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class AuditEventTypeTest {
    @Test
    void onlyFormalEventTypesAreAccepted() {
        assertEquals(AuditEventType.OPERATION_CREATED,
                AuditEventType.fromValue("OPERATION_CREATED"));
        assertEquals(AuditEventType.OPERATION_PROCESSING_STARTED,
                AuditEventType.fromValue("OPERATION_PROCESSING_STARTED"));
        assertThrows(IllegalArgumentException.class,
                () -> AuditEventType.fromValue("OPERATION_STARTED"));
    }
}
