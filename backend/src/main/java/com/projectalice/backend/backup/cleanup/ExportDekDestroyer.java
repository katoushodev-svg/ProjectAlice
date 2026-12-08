package com.projectalice.backend.backup.cleanup;

/** Destroys the Export-only DEK by opaque, non-secret reference; operation must be idempotent. */
@FunctionalInterface
public interface ExportDekDestroyer {
    void destroyAndConfirmAbsent(String dekReference) throws Exception;
}
