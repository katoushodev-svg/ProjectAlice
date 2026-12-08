package com.projectalice.backend.security.administration;

import com.projectalice.backend.security.application.AllowedDeviceCredentialService;
import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceId;
import com.projectalice.backend.security.domain.IssuedAllowedDeviceCredential;
import java.util.List;
import java.util.Objects;

/** Local-only orchestration over the Stage 1 credential core. */
public final class DeviceCredentialLocalAdministration {
    private final AllowedDeviceCredentialService credentials;

    public DeviceCredentialLocalAdministration(AllowedDeviceCredentialService credentials) {
        this.credentials = Objects.requireNonNull(credentials);
    }

    public IssuedAllowedDeviceCredential issue(String displayName) { return credentials.issue(displayName); }
    public List<AllowedDeviceCredential> listActive() { return credentials.listActive(); }
    public IssuedAllowedDeviceCredential rotate(DeviceId id) { return credentials.rotate(id); }
    public void revoke(DeviceId id) { credentials.revoke(id, "USER_REQUEST"); }

    /** Revoke all existing devices before issuing the recovery device. Safe to retry after interruption. */
    public IssuedAllowedDeviceCredential recover(String displayName) {
        for (AllowedDeviceCredential device : credentials.listActive()) {
            credentials.revoke(device.deviceId(), "RECOVERY");
        }
        return credentials.issue(displayName);
    }
}
