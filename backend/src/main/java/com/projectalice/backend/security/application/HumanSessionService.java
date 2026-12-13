package com.projectalice.backend.security.application;

import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.IssuedHumanSession;
import com.projectalice.backend.security.infrastructure.DynamoDbSecurityIdentityRepository;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;

/** Connects device proof to the existing Human Session persistence contract. */
public final class HumanSessionService {
    private final DynamoDbSecurityIdentityRepository sessions;
    private final ObjectProvider<AllowedDeviceCredentialService> devices;
    private final FixedOwnerUserIdProvider ownerId;

    public HumanSessionService(DynamoDbSecurityIdentityRepository sessions,
            ObjectProvider<AllowedDeviceCredentialService> devices, FixedOwnerUserIdProvider ownerId) {
        this.sessions = Objects.requireNonNull(sessions);
        this.devices = Objects.requireNonNull(devices);
        this.ownerId = Objects.requireNonNull(ownerId);
    }

    public IssuedHumanSession issue(String deviceToken) {
        String fixedOwner = ownerId.fixedOwnerUserId();
        AllowedDeviceCredentialService deviceService = devices.getIfAvailable();
        if (deviceService == null) throw new SecurityAuthorityException("Device credential service is unavailable");
        AllowedDeviceCredential device;
        try {
            device = deviceService.authenticate(deviceToken).orElseThrow(DeviceAuthenticationException::new);
        } catch (AllowedDeviceCredentialService.DeviceCredentialUnavailableException unavailable) {
            throw new SecurityAuthorityException("Device credential authority is unavailable", unavailable);
        }
        return sessions.issueSession(fixedOwner, device.deviceId(), device.credentialVersion());
    }

    public DynamoDbSecurityIdentityRepository.AuthenticatedOwner authenticate(String sessionToken) {
        DynamoDbSecurityIdentityRepository.AuthenticatedOwner authenticated = sessions.authenticate(sessionToken);
        if (authenticated == null) return null;
        String fixedOwner = ownerId.fixedOwnerUserId();
        return fixedOwner.equals(authenticated.userId()) ? authenticated : null;
    }

    public DynamoDbSecurityIdentityRepository.AuthenticatedOwner authenticateRequest(
            String sessionToken, String deviceToken, boolean requireDeviceToken) {
        var authenticated = authenticate(sessionToken);
        if (authenticated == null) return null;
        if (deviceToken == null || deviceToken.isBlank()) return requireDeviceToken ? null : authenticated;
        AllowedDeviceCredential device = authenticateDevice(deviceToken);
        if (device == null || !device.deviceId().value().equals(authenticated.deviceId())
                || device.credentialVersion().value() != authenticated.credentialVersion()) return null;
        return authenticated;
    }

    public AllowedDeviceCredential authenticateDevice(String deviceToken) {
        AllowedDeviceCredentialService deviceService = devices.getIfAvailable();
        if (deviceService == null) throw new SecurityAuthorityException("Device credential service is unavailable");
        try { return deviceService.authenticate(deviceToken).orElse(null); }
        catch (AllowedDeviceCredentialService.DeviceCredentialUnavailableException unavailable) {
            throw new SecurityAuthorityException("Device credential authority is unavailable", unavailable);
        }
    }

    public void revoke(String sessionToken, String deviceToken, boolean requireDeviceToken) {
        DynamoDbSecurityIdentityRepository.AuthenticatedOwner authenticated =
                authenticateRequest(sessionToken, deviceToken, requireDeviceToken);
        if (authenticated == null) throw new SessionAuthenticationException();
        sessions.revokeSession(authenticated, "LOGOUT");
    }

    public static final class DeviceAuthenticationException extends RuntimeException {}
    public static final class SessionAuthenticationException extends RuntimeException {}
}
