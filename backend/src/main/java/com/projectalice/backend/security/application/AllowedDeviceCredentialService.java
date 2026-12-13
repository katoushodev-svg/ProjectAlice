package com.projectalice.backend.security.application;

import com.projectalice.backend.security.domain.AllowedDeviceCredential;
import com.projectalice.backend.security.domain.DeviceCredentialVersion;
import com.projectalice.backend.security.domain.DeviceId;
import com.projectalice.backend.security.domain.IssuedAllowedDeviceCredential;
import java.time.Clock;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Issue, verify, rotate, and revoke operations for the single-owner device allowlist. */
public final class AllowedDeviceCredentialService {
    private static final int TOKEN_BYTES = 32;
    private static final Set<String> REVOKE_REASONS = Set.of("USER_REQUEST", "CREDENTIAL_REVOKED", "CREDENTIAL_REPLACED", "RECOVERY");
    private final AllowedDeviceCredentialRepository repository;
    private final DeviceCredentialDigestKeyProvider keys;
    private final DeviceCredentialDigester digester;
    private final SecureRandom random;
    private final Clock clock;

    public AllowedDeviceCredentialService(AllowedDeviceCredentialRepository repository,
            DeviceCredentialDigestKeyProvider keys, DeviceCredentialDigester digester, Clock clock) {
        this(repository, keys, digester, clock, new SecureRandom());
    }

    AllowedDeviceCredentialService(AllowedDeviceCredentialRepository repository,
            DeviceCredentialDigestKeyProvider keys, DeviceCredentialDigester digester, Clock clock, SecureRandom random) {
        this.repository = Objects.requireNonNull(repository);
        this.keys = Objects.requireNonNull(keys);
        this.digester = Objects.requireNonNull(digester);
        this.clock = Objects.requireNonNull(clock);
        this.random = Objects.requireNonNull(random);
    }

    public IssuedAllowedDeviceCredential issue(String displayName) {
        repository.ensureControlInitialized(keys.configuredKeyVersions());
        DeviceId id = DeviceId.generate();
        return issueOrRotate(new AllowedDeviceCredential(id, displayName, AllowedDeviceCredential.Status.ACTIVE,
                new DeviceCredentialVersion(1), clock.instant(), null, null), false);
    }

    public IssuedAllowedDeviceCredential rotate(DeviceId id) {
        Objects.requireNonNull(id);
        repository.ensureControlInitialized(keys.configuredKeyVersions());
        AllowedDeviceCredential current = repository.findByDeviceId(id)
                .filter(d -> d.status() == AllowedDeviceCredential.Status.ACTIVE)
                .orElseThrow(DeviceCredentialNotFoundException::new);
        return issueOrRotate(new AllowedDeviceCredential(id, current.displayName(), AllowedDeviceCredential.Status.ACTIVE,
                current.credentialVersion().next(), current.createdAt(), clock.instant(), null), true,
                current.credentialVersion());
    }

    private IssuedAllowedDeviceCredential issueOrRotate(AllowedDeviceCredential device, boolean rotate) {
        return issueOrRotate(device, rotate, null);
    }

    private IssuedAllowedDeviceCredential issueOrRotate(AllowedDeviceCredential device, boolean rotate,
            DeviceCredentialVersion expectedVersion) {
        byte[] raw = new byte[TOKEN_BYTES];
        random.nextBytes(raw);
        try {
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            int keyVersion = keys.writeKeyVersion();
            String tokenDigest = digester.digest(raw, keyVersion);
            AllowedDeviceCredential stored = rotate
                    ? repository.rotate(device.deviceId(), expectedVersion, tokenDigest, keyVersion)
                    : repository.issue(device, tokenDigest, keyVersion);
            return new IssuedAllowedDeviceCredential(stored, token);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    /** Returns the permitted device identity, or empty for every invalid/unknown/revoked token. */
    public Optional<AllowedDeviceCredential> authenticate(String token) {
        byte[] raw = decodeToken(token);
        if (raw == null) return Optional.empty();
        try {
            repository.ensureControlInitialized(keys.configuredKeyVersions());
            Set<Integer> versions = repository.activeDigestKeyVersions();
            if (versions.isEmpty() || versions.size() > 2) throw new DeviceCredentialUnavailableException();
            AllowedDeviceCredential match = null;
            for (int version : versions) {
                String digest = digester.digest(raw, version);
                Optional<AllowedDeviceCredential> found = repository.findActiveByTokenDigest(version, digest);
                if (found.isPresent()) {
                    if (match != null) throw new DeviceCredentialUnavailableException();
                    match = found.get();
                }
            }
            return Optional.ofNullable(match);
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    public List<AllowedDeviceCredential> listActive() {
        repository.ensureControlInitialized(keys.configuredKeyVersions());
        return repository.listActive();
    }

    public void revoke(DeviceId id, String reasonCode) {
        Objects.requireNonNull(id);
        if (!REVOKE_REASONS.contains(reasonCode)) throw new IllegalArgumentException("Unsupported credential revoke reason");
        repository.ensureControlInitialized(keys.configuredKeyVersions());
        AllowedDeviceCredential current = repository.findByDeviceId(id)
                .filter(d -> d.status() == AllowedDeviceCredential.Status.ACTIVE)
                .orElseThrow(DeviceCredentialNotFoundException::new);
        repository.revoke(id, current.credentialVersion(), reasonCode);
    }

    private static byte[] decodeToken(String token) {
        if (token == null || token.length() != 43 || !token.matches("[A-Za-z0-9_-]{43}")) return null;
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(token);
            if (decoded.length != TOKEN_BYTES || !Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(token)) {
                Arrays.fill(decoded, (byte) 0);
                return null;
            }
            return decoded;
        } catch (IllegalArgumentException invalid) { return null; }
    }

    public static final class DeviceCredentialNotFoundException extends RuntimeException {
        public DeviceCredentialNotFoundException() { super("Active device credential not found"); }
    }

    public static final class DeviceCredentialUnavailableException extends RuntimeException {
        public DeviceCredentialUnavailableException() { super("Device credential service unavailable"); }
    }
}
