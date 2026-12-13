package com.projectalice.backend.audit.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class AuditDeliveryCursorDomainTest {
    @Test
    void advancePreservesUserAndIncrementsSequenceAndVersionExactlyOnce() {
        AuditDeliveryCursor original = new AuditDeliveryCursor("user-1", 0, 1);

        AuditDeliveryCursor first = original.advance(1);
        AuditDeliveryCursor second = first.advance(2);

        assertEquals(new AuditDeliveryCursor("user-1", 1, 2), first);
        assertEquals(new AuditDeliveryCursor("user-1", 2, 3), second);
        assertEquals(new AuditDeliveryCursor("user-1", 0, 1), original);
    }

    @Test
    void advanceRejectsGapsRepeatsAndEarlierSequencesWithoutChangingCursor() {
        AuditDeliveryCursor cursor = new AuditDeliveryCursor("user-1", 41, 3);

        assertThrows(IllegalArgumentException.class, () -> cursor.advance(43));
        assertThrows(IllegalArgumentException.class, () -> cursor.advance(41));
        assertThrows(IllegalArgumentException.class, () -> cursor.advance(40));
        assertEquals(new AuditDeliveryCursor("user-1", 41, 3), cursor);
    }

    @Test
    void advanceCanReachMaximumSequenceAndVersion() {
        AuditDeliveryCursor cursor = new AuditDeliveryCursor("user-1", Long.MAX_VALUE - 1, Long.MAX_VALUE - 1);

        assertEquals(new AuditDeliveryCursor("user-1", Long.MAX_VALUE, Long.MAX_VALUE),
                cursor.advance(Long.MAX_VALUE));
    }

    @Test
    void advanceRejectsVersionOverflow() {
        AuditDeliveryCursor cursor = new AuditDeliveryCursor("user-1", 41, Long.MAX_VALUE);

        assertThrows(IllegalStateException.class, () -> cursor.advance(42));
        assertEquals(new AuditDeliveryCursor("user-1", 41, Long.MAX_VALUE), cursor);
    }

    @Test
    void advanceCannotWrapMaximumSequenceToNegative() {
        AuditDeliveryCursor cursor = new AuditDeliveryCursor("user-1", Long.MAX_VALUE, 1);

        assertThrows(IllegalArgumentException.class, () -> cursor.advance(Long.MIN_VALUE));
        assertThrows(IllegalArgumentException.class, () -> cursor.advance(Long.MAX_VALUE));
        assertEquals(new AuditDeliveryCursor("user-1", Long.MAX_VALUE, 1), cursor);
    }

    @Test
    void constructorRejectsInvalidCursorState() {
        assertThrows(NullPointerException.class, () -> new AuditDeliveryCursor(null, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new AuditDeliveryCursor(" ", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new AuditDeliveryCursor("user-1", -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new AuditDeliveryCursor("user-1", 0, 0));
    }
}