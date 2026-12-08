package com.projectalice.backend.security.administration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.projectalice.backend.security.application.AllowedDeviceCredentialService;
import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import com.projectalice.backend.security.domain.IssuedAllowedDeviceCredential;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class DeviceCredentialLocalAdministrationTest {
    private final AllowedDeviceCredentialService core = mock(AllowedDeviceCredentialService.class);
    private final DeviceCredentialLocalAdministration administration = new DeviceCredentialLocalAdministration(core);

    @Test
    void recoveryRevokesAllActiveDevicesThenIssuesReplacementWithoutSession() {
        DeviceId first = DeviceId.generate();
        DeviceId second = DeviceId.generate();
        when(core.listActive()).thenReturn(List.of(device(first), device(second)));
        IssuedAllowedDeviceCredential issued = new IssuedAllowedDeviceCredential(device(DeviceId.generate()), "one-time-token");
        when(core.issue("Mac mini recovery")).thenReturn(issued);

        assertEquals(issued, administration.recover("Mac mini recovery"));

        InOrder order = inOrder(core);
        order.verify(core).listActive();
        order.verify(core).revoke(first, "RECOVERY");
        order.verify(core).revoke(second, "RECOVERY");
        order.verify(core).issue("Mac mini recovery");
    }

    @Test
    void individualRevokeUsesCoreAndUserRequestAuditReason() {
        DeviceId id = DeviceId.generate();
        administration.revoke(id);
        verify(core).revoke(id, "USER_REQUEST");
    }

    private static AllowedDeviceCredential device(DeviceId id) {
        return new AllowedDeviceCredential(id, "test device", AllowedDeviceCredential.Status.ACTIVE,
                new DeviceCredentialVersion(1), Instant.parse("2026-01-01T00:00:00Z"), null, null);
    }
}
