package com.projectalice.backend.security.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import com.projectalice.backend.security.domain.IssuedAllowedDeviceCredential;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AllowedDeviceCredentialDomainTest {
    @Test void validatesDeviceIdentityVersionAndNormalizesDisplayName() {
        var id = new DeviceId(UUID.randomUUID().toString());
        assertEquals("Mac Mini", AllowedDeviceCredential.normalizeDisplayName("Ｍａｃ Mini"));
        assertEquals(2, new DeviceCredentialVersion(1).next().value());
        assertThrows(IllegalArgumentException.class, () -> new DeviceId("not-a-uuid"));
        assertThrows(IllegalArgumentException.class, () -> new DeviceCredentialVersion(0));
        assertThrows(IllegalArgumentException.class, () -> AllowedDeviceCredential.normalizeDisplayName("bad\nname"));
        var device = new AllowedDeviceCredential(id, "Mac Mini", AllowedDeviceCredential.Status.ACTIVE,
                new DeviceCredentialVersion(1), Instant.EPOCH, null, null);
        var issued = new IssuedAllowedDeviceCredential(device, "sensitive-token");
        assertFalse(issued.toString().contains("sensitive-token"));
    }
}
