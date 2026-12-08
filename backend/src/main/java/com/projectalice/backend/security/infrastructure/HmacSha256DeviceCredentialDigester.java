package com.projectalice.backend.security.infrastructure;

import com.projectalice.backend.security.application.DeviceCredentialDigestKeyProvider;
import com.projectalice.backend.security.application.DeviceCredentialDigester;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Mac;

public final class HmacSha256DeviceCredentialDigester implements DeviceCredentialDigester {
    private static final byte[] DOMAIN = "alice-allowed-device-token\0".getBytes(StandardCharsets.US_ASCII);
    private final DeviceCredentialDigestKeyProvider keys;

    public HmacSha256DeviceCredentialDigester(DeviceCredentialDigestKeyProvider keys) {
        this.keys = Objects.requireNonNull(keys);
    }

    @Override public String digest(byte[] rawToken, int keyVersion) {
        if (rawToken == null || rawToken.length != 32 || keyVersion < 1)
            throw new IllegalArgumentException("Invalid device credential material");
        byte[] encodedKey = null;
        try {
            var key = keys.keyForVersion(keyVersion);
            if (key == null || !"HmacSHA256".equalsIgnoreCase(key.getAlgorithm()))
                throw new GeneralSecurityException();
            encodedKey = key.getEncoded();
            if (encodedKey == null || encodedKey.length < 32) throw new GeneralSecurityException();
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update(DOMAIN);
            mac.update(Integer.toString(keyVersion).getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) 0);
            byte[] digest = mac.doFinal(rawToken);
            try { return Base64.getUrlEncoder().withoutPadding().encodeToString(digest); }
            finally { Arrays.fill(digest, (byte) 0); }
        } catch (Exception failure) {
            throw new EnvironmentDeviceCredentialDigestKeyProvider.DeviceCredentialConfigurationException();
        } finally {
            if (encodedKey != null) Arrays.fill(encodedKey, (byte) 0);
        }
    }

    public static boolean constantTimeEquals(String expected, String actual) {
        if (expected == null || actual == null || !expected.matches("[A-Za-z0-9_-]{43}")
                || !actual.matches("[A-Za-z0-9_-]{43}")) return false;
        return java.security.MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII));
    }

    private static final class GeneralSecurityException extends Exception { private static final long serialVersionUID = 1L; }
}
