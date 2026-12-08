package com.projectalice.backend.security.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import com.projectalice.backend.security.domain.IssuedHumanSession;
import com.projectalice.backend.security.infrastructure.DynamoDbSecurityIdentityRepository;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class HumanSessionServiceTest {
    private static final String OWNER = "d6baf7f1-e333-4428-8f0f-2db0cbba7109";
    private static final DeviceId DEVICE = new DeviceId("49c3ee2c-74ce-4cc8-9ef3-a2b27a4b33d4");

    @Test
    void issuesOnlyForVerifiedDeviceAndConfiguredOwner() {
        var repo = mock(DynamoDbSecurityIdentityRepository.class);
        var deviceService = mock(AllowedDeviceCredentialService.class);
        @SuppressWarnings("unchecked") ObjectProvider<AllowedDeviceCredentialService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(deviceService);
        when(deviceService.authenticate("device-token")).thenReturn(Optional.of(device()));
        var issued = new IssuedHumanSession("sid", "session-token", Instant.parse("2026-12-06T12:00:00Z"));
        when(repo.issueSession(OWNER, DEVICE, new DeviceCredentialVersion(3))).thenReturn(issued);

        var service = new HumanSessionService(repo, provider, () -> OWNER);
        assertEquals(issued, service.issue("device-token"));
        verify(repo).issueSession(OWNER, DEVICE, new DeviceCredentialVersion(3));
    }

    @Test
    void unknownDeviceCredentialCannotIssueSession() {
        var repo = mock(DynamoDbSecurityIdentityRepository.class);
        var deviceService = mock(AllowedDeviceCredentialService.class);
        @SuppressWarnings("unchecked") ObjectProvider<AllowedDeviceCredentialService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(deviceService);
        when(deviceService.authenticate("unknown")).thenReturn(Optional.empty());
        var service = new HumanSessionService(repo, provider, () -> OWNER);
        assertThrows(HumanSessionService.DeviceAuthenticationException.class, () -> service.issue("unknown"));
        verify(repo, org.mockito.Mockito.never()).issueSession(any(), any(), any());
    }

    @Test
    void ownerConfigurationFailureFailsClosed() {
        var service = new HumanSessionService(mock(DynamoDbSecurityIdentityRepository.class),
                mock(ObjectProvider.class), () -> { throw new SecurityAuthorityException("missing"); });
        assertThrows(SecurityAuthorityException.class, () -> service.issue("device-token"));
    }

    @Test
    void requestDeviceProofMustMatchSessionBinding() {
        var repo = mock(DynamoDbSecurityIdentityRepository.class);
        var owner = mock(DynamoDbSecurityIdentityRepository.AuthenticatedOwner.class);
        when(owner.deviceId()).thenReturn(DEVICE.value()); when(owner.credentialVersion()).thenReturn(3L);
        when(owner.userId()).thenReturn(OWNER); when(repo.authenticate("session-token")).thenReturn(owner);
        var deviceService = mock(AllowedDeviceCredentialService.class);
        @SuppressWarnings("unchecked") ObjectProvider<AllowedDeviceCredentialService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(deviceService);
        when(deviceService.authenticate("device-token")).thenReturn(Optional.of(device()));
        var service = new HumanSessionService(repo, provider, () -> OWNER);
        assertEquals(owner, service.authenticateRequest("session-token", "device-token", true));
        when(deviceService.authenticate("other-device-token")).thenReturn(Optional.of(new AllowedDeviceCredential(
                new DeviceId("04d4203c-402a-4350-a273-39c53a789ae9"), "other", AllowedDeviceCredential.Status.ACTIVE,
                new DeviceCredentialVersion(1), Instant.parse("2026-12-01T00:00:00Z"), null, null)));
        org.junit.jupiter.api.Assertions.assertNull(service.authenticateRequest("session-token", "other-device-token", true));
    }

    private static AllowedDeviceCredential device() {
        return new AllowedDeviceCredential(DEVICE, "Mac mini", AllowedDeviceCredential.Status.ACTIVE,
                new DeviceCredentialVersion(3), Instant.parse("2026-12-01T00:00:00Z"), null, null);
    }
}
