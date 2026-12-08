package com.projectalice.backend.security.domain;

import java.time.Instant;

/** Raw token is returned once and must never be logged or persisted. */
public record IssuedHumanSession(String sessionId, String token, Instant expiresAt) {
    @Override public String toString() {
        return "IssuedHumanSession[sessionId=" + sessionId + ", token=[REDACTED], expiresAt=" + expiresAt + "]";
    }
}
