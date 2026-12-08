package com.projectalice.backend.security.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EnvironmentDeviceCredentialDigestKeyProviderTest {
    @Test void loadsDedicatedVersionedKeyAndExposesOnlyConfiguredVersions() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        var provider = new EnvironmentDeviceCredentialDigestKeyProvider(Map.of(
                "ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION", "2",
                "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V1_BASE64", key,
                "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V2_BASE64", key));
        assertEquals(2, provider.writeKeyVersion());
        assertEquals(java.util.Set.of(1, 2), provider.configuredKeyVersions());
        assertEquals("HmacSHA256", provider.keyForVersion(1).getAlgorithm());
    }

    @Test void missingMalformedShortOrExcessKeysFailClosed() {
        assertThrows(EnvironmentDeviceCredentialDigestKeyProvider.DeviceCredentialConfigurationException.class,
                () -> new EnvironmentDeviceCredentialDigestKeyProvider(Map.of()));
        assertThrows(EnvironmentDeviceCredentialDigestKeyProvider.DeviceCredentialConfigurationException.class,
                () -> new EnvironmentDeviceCredentialDigestKeyProvider(Map.of(
                        "ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION", "1",
                        "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V1_BASE64", "not-base64")));
        assertThrows(EnvironmentDeviceCredentialDigestKeyProvider.DeviceCredentialConfigurationException.class,
                () -> new EnvironmentDeviceCredentialDigestKeyProvider(Map.of(
                        "ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION", "1",
                        "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V1_BASE64", Base64.getEncoder().encodeToString(new byte[16]))));
        assertThrows(EnvironmentDeviceCredentialDigestKeyProvider.DeviceCredentialConfigurationException.class,
                () -> new EnvironmentDeviceCredentialDigestKeyProvider(Map.of(
                        "ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION", "3",
                        "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V1_BASE64", Base64.getEncoder().encodeToString(new byte[32]),
                        "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V2_BASE64", Base64.getEncoder().encodeToString(new byte[32]),
                        "ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V3_BASE64", Base64.getEncoder().encodeToString(new byte[32]))));
    }
}
