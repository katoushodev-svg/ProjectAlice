package com.projectalice.backend.security.application;

public final class SecurityAuthorityException extends RuntimeException {
    public SecurityAuthorityException(String message) { super(message); }
    public SecurityAuthorityException(String message, Throwable cause) { super(message, cause); }
}
