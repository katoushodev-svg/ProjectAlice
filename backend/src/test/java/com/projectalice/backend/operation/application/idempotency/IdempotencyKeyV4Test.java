package com.projectalice.backend.operation.application.idempotency;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class IdempotencyKeyV4Test {
    @Test void validatesVersionAndVariantNormalizesCaseAndHashesCanonicalUtf8() {
        var upper = IdempotencyKeyV4.parse("550E8400-E29B-41D4-A716-446655440000");
        var lower = IdempotencyKeyV4.parse("550e8400-e29b-41d4-a716-446655440000");
        assertEquals(lower.canonicalValue(), upper.canonicalValue());
        assertEquals(lower.lowercaseHexHash(), upper.lowercaseHexHash());
        assertEquals(64, lower.lowercaseHexHash().length());
        assertEquals("a3a9e1ed9732cab28868127be00f1ce921acaefdd5c3b23a6e9e0072bd9c1a34",
                lower.lowercaseHexHash());
    }

    @Test void rejectsNonV4OrInvalidVariant() {
        assertThrows(IdempotencyKeyV4.InvalidKeyException.class,
                () -> IdempotencyKeyV4.parse("550e8400-e29b-11d4-a716-446655440000"));
        assertThrows(IdempotencyKeyV4.InvalidKeyException.class,
                () -> IdempotencyKeyV4.parse("550e8400-e29b-41d4-7716-446655440000"));
    }
}
