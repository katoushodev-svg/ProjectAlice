package com.projectalice.backend.security.infrastructure;

import com.projectalice.backend.security.application.FixedOwnerUserIdProvider;
import com.projectalice.backend.security.application.SecurityAuthorityException;
import java.util.UUID;

public final class EnvironmentFixedOwnerUserIdProvider implements FixedOwnerUserIdProvider {
    @Override public String fixedOwnerUserId() {
        String value = System.getenv("ALICE_FIXED_OWNER_USER_ID");
        try {
            if (value == null || !UUID.fromString(value).toString().equals(value)) throw new IllegalArgumentException();
            return value;
        } catch (RuntimeException invalid) {
            throw new SecurityAuthorityException("Fixed OWNER configuration is unavailable or invalid", invalid);
        }
    }
}
