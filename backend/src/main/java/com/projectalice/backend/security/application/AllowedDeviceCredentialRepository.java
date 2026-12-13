package com.projectalice.backend.security.application;

import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface AllowedDeviceCredentialRepository {
    void ensureControlInitialized(Set<Integer> configuredKeyVersions);
    Set<Integer> activeDigestKeyVersions();
    AllowedDeviceCredential issue(AllowedDeviceCredential device, String tokenDigest, int digestKeyVersion);
    Optional<AllowedDeviceCredential> findActiveByTokenDigest(int digestKeyVersion, String tokenDigest);
    Optional<AllowedDeviceCredential> findByDeviceId(DeviceId deviceId);
    List<AllowedDeviceCredential> listActive();
    AllowedDeviceCredential rotate(DeviceId deviceId, DeviceCredentialVersion expectedVersion,
            String tokenDigest, int digestKeyVersion);
    void revoke(DeviceId deviceId, DeviceCredentialVersion expectedVersion, String reasonCode);
}
