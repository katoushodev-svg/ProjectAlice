package com.projectalice.backend.security.infrastructure;

import com.projectalice.backend.security.application.DeviceCredentialDigestKeyProvider;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** Loads a dedicated, deployment-injected HMAC key. There is no generated or fallback key. */
public final class EnvironmentDeviceCredentialDigestKeyProvider implements DeviceCredentialDigestKeyProvider {
    private final int writeVersion;
    private final Map<Integer, SecretKey> keys;

    public EnvironmentDeviceCredentialDigestKeyProvider() { this(System.getenv()); }

    public EnvironmentDeviceCredentialDigestKeyProvider(Map<String, String> environment) {
        if (environment == null) throw new DeviceCredentialConfigurationException();
        try {
            String configuredWriteVersion = environment.get("ALICE_DEVICE_CREDENTIAL_DIGEST_WRITE_KEY_VERSION");
            if (configuredWriteVersion == null || !configuredWriteVersion.matches("[1-9][0-9]{0,8}"))
                throw new DeviceCredentialConfigurationException();
            writeVersion = Integer.parseInt(configuredWriteVersion);
            if (writeVersion > 1_000_000) throw new DeviceCredentialConfigurationException();
            Map<Integer, SecretKey> loaded = new HashMap<>();
            var pattern = java.util.regex.Pattern.compile("ALICE_DEVICE_CREDENTIAL_DIGEST_KEY_V([1-9][0-9]{0,8})_BASE64");
            for (var entry : environment.entrySet()) {
                var matcher = pattern.matcher(entry.getKey());
                if (!matcher.matches()) continue;
                int version = Integer.parseInt(matcher.group(1));
                if (version > writeVersion || entry.getValue() == null || entry.getValue().isBlank())
                    throw new DeviceCredentialConfigurationException();
                byte[] bytes = Base64.getDecoder().decode(entry.getValue());
                try {
                    if (bytes.length < 32) throw new DeviceCredentialConfigurationException();
                    loaded.put(version, new SecretKeySpec(bytes, "HmacSHA256"));
                } finally { Arrays.fill(bytes, (byte) 0); }
            }
            if (!loaded.containsKey(writeVersion) || loaded.isEmpty() || loaded.size() > 2)
                throw new DeviceCredentialConfigurationException();
            keys = Map.copyOf(loaded);
        } catch (IllegalArgumentException invalid) {
            throw new DeviceCredentialConfigurationException();
        }
    }

    @Override public int writeKeyVersion() { return writeVersion; }
    @Override public Set<Integer> configuredKeyVersions() { return Set.copyOf(new TreeSet<>(keys.keySet())); }
    @Override public SecretKey keyForVersion(int version) {
        SecretKey key = keys.get(version);
        if (key == null) throw new DeviceCredentialConfigurationException();
        return key;
    }

    public static final class DeviceCredentialConfigurationException extends RuntimeException {
        public DeviceCredentialConfigurationException() { super("Device credential key configuration is unavailable or invalid"); }
    }
}
