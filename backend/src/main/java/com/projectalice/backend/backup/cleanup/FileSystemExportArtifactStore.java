package com.projectalice.backend.backup.cleanup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import java.util.Objects;
import java.util.regex.Pattern;

/** Restricted local artifact cleanup adapter; locators are opaque generated filenames, never paths. */
public final class FileSystemExportArtifactStore implements ExportArtifactStore {
    private static final Pattern LOCATOR = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\\.alice-export");
    private final Path root;

    public FileSystemExportArtifactStore(Path configuredRoot) {
        Objects.requireNonNull(configuredRoot);
        if (!configuredRoot.isAbsolute()) throw new IllegalArgumentException("artifact directory must be absolute");
        try {
            Path normalized = configuredRoot.normalize();
            if (Files.isSymbolicLink(normalized) || !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS))
                throw new IllegalArgumentException("artifact directory is unavailable");
            this.root = normalized.toRealPath();
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(this.root, LinkOption.NOFOLLOW_LINKS);
            if (permissions.stream().anyMatch(permission -> switch (permission) {
                case GROUP_READ, GROUP_WRITE, GROUP_EXECUTE, OTHERS_READ, OTHERS_WRITE, OTHERS_EXECUTE -> true;
                default -> false;
            })) throw new IllegalArgumentException("artifact directory permissions are too broad");
        } catch (IOException failure) {
            throw new IllegalArgumentException("artifact directory is unavailable");
        } catch (UnsupportedOperationException failure) {
            throw new IllegalArgumentException("artifact directory permissions cannot be verified");
        }
    }

    @Override public void deleteAndConfirmAbsent(String internalLocator) throws IOException {
        if (internalLocator == null || !LOCATOR.matcher(internalLocator).matches())
            throw new IllegalArgumentException("invalid internal artifact locator");
        Path target = root.resolve(internalLocator).normalize();
        if (!target.getParent().equals(root) || Files.isSymbolicLink(target))
            throw new IllegalArgumentException("artifact locator is outside the configured store");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("artifact locator does not identify a regular file");
        Files.deleteIfExists(target);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("artifact deletion was not confirmed");
    }
}
