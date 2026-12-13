package com.projectalice.backend.operation.application.idempotency;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class MemoryExportRequestDigestTest {
    private final MemoryExportRequestDigest digester = new MemoryExportRequestDigest(
            new GenericOperationDigestSecretProvider() {
                @Override public String activeVersion() { return "generic-operation-hmac-v1"; }
                @Override public javax.crypto.SecretKey secretFor(String version) {
                    return new SecretKeySpec(new byte[32], "HmacSHA256");
                }
            });

    @Test void exportSchemaIncludesExactPassphraseAndReturnsVersionMetadata() {
        var result = digester.digest(Map.of("passphrase", "longenough-passphrase"));
        assertEquals(64, result.digest().length());
        assertEquals(1, result.requestSchemaVersion());
        assertEquals(1, result.digestVersion());
        assertEquals("generic-operation-hmac-v1", result.secretVersion());
        assertEquals("c991b8a3590b6cfce474b733389cd383e97220ccc8d3671995399a6cb0528a7c",
                result.digest());
        assertFalse(MemoryExportRequestDigest.matches(result.digest(), "0".repeat(64)));
        assertTrue(MemoryExportRequestDigest.matches(result.digest(), result.digest()));
    }

    @Test void rejectsUnknownNullAndInvalidPassphraseWithoutDigesting() {
        assertThrows(MemoryExportRequestDigest.InvalidExportRequestException.class,
                () -> digester.digest(Map.of("passphrase", "valid-passphrase", "extra", "x")));
        assertThrows(MemoryExportRequestDigest.InvalidExportRequestException.class,
                () -> digester.digest(java.util.Collections.singletonMap("passphrase", null)));
        assertThrows(MemoryExportRequestDigest.InvalidExportRequestException.class,
                () -> digester.digest(Map.of("passphrase", "             ")));
    }

    @Test void distinctPassphrasesProduceDistinctDigestsAndMalformedDigestNeverMatches() {
        String first = digester.digest(Map.of("passphrase", "longenough-passphrase")).digest();
        String second = digester.digest(Map.of("passphrase", "another-passphrase-value")).digest();
        assertFalse(MemoryExportRequestDigest.matches(first, second));
        assertFalse(MemoryExportRequestDigest.matches("not-hex", first));
    }
}
