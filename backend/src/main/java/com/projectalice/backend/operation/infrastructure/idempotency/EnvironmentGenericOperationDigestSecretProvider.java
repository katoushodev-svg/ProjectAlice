package com.projectalice.backend.operation.infrastructure.idempotency;

import com.projectalice.backend.operation.application.idempotency.GenericOperationDigestSecretProvider;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** Local secret provider. Configure a Base64 key of at least 32 bytes per logical version. */
public final class EnvironmentGenericOperationDigestSecretProvider implements GenericOperationDigestSecretProvider {
    private static final String ACTIVE = "ALICE_GENERIC_OPERATION_ACTIVE_SECRET_VERSION";
    private static final String PREFIX = "ALICE_GENERIC_OPERATION_HMAC_SECRET_";

    @Override public String activeVersion() {
        String value = System.getenv(ACTIVE);
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"))
            throw new SecretUnavailableException();
        return value;
    }

    @Override public SecretKey secretFor(String version) {
        if (version == null || !version.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}"))
            throw new SecretUnavailableException();
        String suffix = HexFormat.of().formatHex(version.getBytes(StandardCharsets.UTF_8));
        String encoded = System.getenv(PREFIX + suffix);
        if (encoded == null) throw new SecretUnavailableException();
        try {
            byte[] key = Base64.getDecoder().decode(encoded);
            if (key.length < 32) throw new SecretUnavailableException();
            return new SecretKeySpec(key, "HmacSHA256");
        } catch (IllegalArgumentException invalid) { throw new SecretUnavailableException(); }
    }

    public static final class SecretUnavailableException extends RuntimeException {
        public SecretUnavailableException() { super("Idempotency digest secret is unavailable"); }
    }
}
