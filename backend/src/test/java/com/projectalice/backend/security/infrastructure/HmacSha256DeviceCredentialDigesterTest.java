package com.projectalice.backend.security.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HmacSha256DeviceCredentialDigesterTest {
    @Test void producesStableVersionedFullHmacAndDifferentVersionDigests() {
        var keys = new EnvironmentDeviceCredentialDigestKeyProvider(Map.of(
                "ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION", "2",
                "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V1_BASE64", Base64.getEncoder().encodeToString(new byte[32]),
                "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V2_BASE64", Base64.getEncoder().encodeToString(fill(32, (byte) 1))));
        var digester = new HmacSha256DeviceCredentialDigester(keys);
        byte[] token = fill(32, (byte) 7);
        String digest = digester.digest(token, 2);
        assertEquals(43, digest.length());
        assertEquals(digest, digester.digest(token, 2));
        assertNotEquals(digest, digester.digest(token, 1));
        assertTrue(HmacSha256DeviceCredentialDigester.constantTimeEquals(digest, digest));
        assertFalse(HmacSha256DeviceCredentialDigester.constantTimeEquals(digest, digester.digest(fill(32, (byte) 8), 2)));
        assertFalse(HmacSha256DeviceCredentialDigester.constantTimeEquals(digest, "short"));
    }

    private static byte[] fill(int size, byte value) {
        byte[] bytes = new byte[size]; java.util.Arrays.fill(bytes, value); return bytes;
    }
}
