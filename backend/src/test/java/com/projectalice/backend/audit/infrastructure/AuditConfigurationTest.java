package com.projectalice.backend.audit.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class AuditConfigurationTest {
    @Test
    void auditTableNamesExposeConfiguredPhysicalNames() {
        AuditTableNames names = new AuditTableNames(
                "project-alice-audit-event-local",
                "project-alice-audit-coordination-local");

        assertEquals("project-alice-audit-event-local", names.eventTableName());
        assertEquals("project-alice-audit-coordination-local", names.coordinationTableName());
    }

    @Test
    void auditTableNamesRejectBlankNames() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new AuditTableNames("", "project-alice-audit-coordination-local"));
    }
}
