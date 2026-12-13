package com.projectalice.backend.operation.application.idempotency;

import javax.crypto.SecretKey;

/** Supplies versioned secrets without exposing key material to intake or persistence code. */
public interface GenericOperationDigestSecretProvider {
    String activeVersion();
    SecretKey secretFor(String version);
}
