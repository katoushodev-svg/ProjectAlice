package com.projectalice.backend.security.application;

public interface DeviceCredentialDigester {
    String digest(byte[] rawToken, int keyVersion);
}
