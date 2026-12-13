package com.projectalice.backend.backup.cleanup;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class FileSystemExportArtifactStoreTest {
    @TempDir Path directory;

    @Test void deletesEncryptedArtifactAndTreatsAbsenceAsSuccess() throws Exception {
        String locator = "4d82c12d-6a39-4df2-9c18-8dd3c431f823.alice-export";
        Path artifact = directory.resolve(locator);
        Files.writeString(artifact, "ciphertext");
        var store = new FileSystemExportArtifactStore(directory);
        store.deleteAndConfirmAbsent(locator);
        store.deleteAndConfirmAbsent(locator);
        assertFalse(Files.exists(artifact));
    }

    @Test void rejectsPathTraversalAndSymlinkEscape() throws Exception {
        var store = new FileSystemExportArtifactStore(directory);
        assertThrows(IllegalArgumentException.class, () -> store.deleteAndConfirmAbsent("../secret"));
        Path outside = Files.createTempFile("alice-export-outside", ".tmp");
        Path link = directory.resolve("4d82c12d-6a39-4df2-9c18-8dd3c431f823.alice-export");
        try {
            Files.createSymbolicLink(link, outside);
            assertThrows(IllegalArgumentException.class, () -> store.deleteAndConfirmAbsent(link.getFileName().toString()));
            assertTrue(Files.exists(outside));
        } finally {
            Files.deleteIfExists(link);
            Files.deleteIfExists(outside);
        }
    }
}
