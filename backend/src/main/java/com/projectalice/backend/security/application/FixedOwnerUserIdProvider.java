package com.projectalice.backend.security.application;

/** Supplies the single OWNER identity from backend process configuration. */
public interface FixedOwnerUserIdProvider {
    String fixedOwnerUserId();
}
