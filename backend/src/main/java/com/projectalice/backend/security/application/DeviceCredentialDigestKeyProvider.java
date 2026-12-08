package com.projectalice.backend.security.application;

import java.util.Set;
import javax.crypto.SecretKey;

public interface DeviceCredentialDigestKeyProvider {
    int writeKeyVersion();
    Set<Integer> configuredKeyVersions();
    SecretKey keyForVersion(int version);
}
