package com.projectalice.backend.security.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AllowedDeviceCredentialServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-06T01:02:03Z");

    @Test void issueReturns256BitTokenButPersistsOnlyDigest() {
        var repository = mock(AllowedDeviceCredentialRepository.class);
        var keys = mock(DeviceCredentialDigestKeyProvider.class);
        var digester = mock(DeviceCredentialDigester.class);
        when(keys.configuredKeyVersions()).thenReturn(Set.of(1)); when(keys.writeKeyVersion()).thenReturn(1);
        when(digester.digest(any(), eq(1))).thenReturn("D".repeat(43));
        when(repository.issue(any(), anyString(), eq(1))).thenAnswer(invocation -> invocation.getArgument(0));
        var service = new AllowedDeviceCredentialService(repository, keys, digester, Clock.fixed(NOW, ZoneOffset.UTC));

        var issued = service.issue("Mac mini");
        assertEquals(32, java.util.Base64.getUrlDecoder().decode(issued.token()).length);
        verify(repository).ensureControlInitialized(Set.of(1));
        verify(repository).issue(any(AllowedDeviceCredential.class), eq("D".repeat(43)), eq(1));
        verifyNoMoreInteractions(repository);
        assertFalse(issued.toString().contains(issued.token()));
    }

    @Test void authenticateHidesMalformedAndUnknownTokensAndReturnsOnlyActiveDeviceMetadata() {
        var repository = mock(AllowedDeviceCredentialRepository.class);
        var keys = mock(DeviceCredentialDigestKeyProvider.class);
        var digester = mock(DeviceCredentialDigester.class);
        when(keys.configuredKeyVersions()).thenReturn(Set.of(1));
        when(repository.activeDigestKeyVersions()).thenReturn(Set.of(1));
        when(digester.digest(any(), eq(1))).thenReturn("D".repeat(43));
        var id = new DeviceId(UUID.randomUUID().toString());
        var device = new AllowedDeviceCredential(id, "Mac mini", AllowedDeviceCredential.Status.ACTIVE,
                new DeviceCredentialVersion(1), NOW, null, null);
        when(repository.findActiveByTokenDigest(1, "D".repeat(43))).thenReturn(Optional.of(device));
        var service = new AllowedDeviceCredentialService(repository, keys, digester, Clock.fixed(NOW, ZoneOffset.UTC));

        assertTrue(service.authenticate("bad").isEmpty());
        verify(repository, never()).findActiveByTokenDigest(anyInt(), anyString());
        clearInvocations(repository);
        assertEquals(id, service.authenticate(java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(new byte[32])).orElseThrow().deviceId());
        verify(repository).findActiveByTokenDigest(1, "D".repeat(43));
    }

    @Test void rotateAndRevokeUseTheCurrentDeviceVersion() {
        var repository = mock(AllowedDeviceCredentialRepository.class);
        var keys = mock(DeviceCredentialDigestKeyProvider.class);
        var digester = mock(DeviceCredentialDigester.class);
        when(keys.configuredKeyVersions()).thenReturn(Set.of(1)); when(keys.writeKeyVersion()).thenReturn(1);
        when(digester.digest(any(), eq(1))).thenReturn("R".repeat(43));
        var id = new DeviceId(UUID.randomUUID().toString());
        var active = new AllowedDeviceCredential(id, "Mac mini", AllowedDeviceCredential.Status.ACTIVE,
                new DeviceCredentialVersion(4), NOW, null, null);
        when(repository.findByDeviceId(id)).thenReturn(Optional.of(active));
        when(repository.rotate(eq(id), eq(active.credentialVersion()), anyString(), eq(1))).thenReturn(
                new AllowedDeviceCredential(id, "Mac mini", AllowedDeviceCredential.Status.ACTIVE,
                        new DeviceCredentialVersion(5), NOW, NOW, null));
        var service = new AllowedDeviceCredentialService(repository, keys, digester, Clock.fixed(NOW, ZoneOffset.UTC));

        assertEquals(5, service.rotate(id).device().credentialVersion().value());
        service.revoke(id, "USER_REQUEST");
        verify(repository).rotate(eq(id), eq(active.credentialVersion()), eq("R".repeat(43)), eq(1));
        verify(repository).revoke(id, active.credentialVersion(), "USER_REQUEST");
        assertThrows(IllegalArgumentException.class, () -> service.revoke(id, "free-form"));
    }
}
