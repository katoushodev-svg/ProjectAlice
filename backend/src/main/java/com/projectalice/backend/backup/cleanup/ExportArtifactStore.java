package com.projectalice.backend.backup.cleanup;

/** Removes a sealed Export artifact. Implementations must treat an already absent artifact as deleted. */
@FunctionalInterface
public interface ExportArtifactStore {
    void deleteAndConfirmAbsent(String internalLocator) throws Exception;
}
