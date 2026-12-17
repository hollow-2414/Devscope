package io.devscope.storage.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves platform-appropriate local storage paths and restricts directory/file permissions
 * to the current user where supported by the host filesystem.
 */
public final class PlatformStoragePathProvider {

    private final Path baseDir;

    public PlatformStoragePathProvider(Path baseDir) {
        this.baseDir = Objects.requireNonNull(baseDir, "baseDir must not be null").toAbsolutePath().normalize();
    }

    public static Path defaultBaseDirectory() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isBlank()) {
                return Path.of(localAppData, "DevScope");
            }
        }
        return Path.of(System.getProperty("user.home", "."), ".devscope");
    }

    public Path baseDir() {
        return baseDir;
    }

    public Path dataDir() {
        return baseDir.resolve("data");
    }

    public Path segmentsDir() {
        return dataDir().resolve("segments");
    }

    public Path indexDir() {
        return dataDir().resolve("index");
    }

    public Path quarantineDir() {
        return dataDir().resolve("quarantine");
    }

    public Path exportsDir() {
        return dataDir().resolve("exports");
    }

    public Optional<String> ensureDirectories() throws IOException {
        List<Path> dirs = List.of(baseDir, dataDir(), segmentsDir(), indexDir(), quarantineDir(), exportsDir());
        StringBuilder warnings = new StringBuilder();
        for (Path dir : dirs) {
            Files.createDirectories(dir);
            if (Files.isSymbolicLink(dir)) {
                throw new SecurityException("Storage directory must not be a symlink: " + dir);
            }
            Optional<String> permWarning = restrictToOwnerOnly(dir, true);
            permWarning.ifPresent(w -> {
                if (!warnings.isEmpty()) {
                    warnings.append("; ");
                }
                warnings.append(w);
            });
        }
        return warnings.isEmpty() ? Optional.empty() : Optional.of(warnings.toString());
    }

    public static Optional<String> restrictToOwnerOnly(Path path, boolean isDirectory) {
        try {
            PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (posix != null) {
                Set<PosixFilePermission> perms = isDirectory
                    ? EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE)
                    : EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
                posix.setPermissions(perms);
                return Optional.empty();
            }
            AclFileAttributeView aclView = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (aclView != null) {
                UserPrincipal owner = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS);
                AclEntry entry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build();
                aclView.setAcl(List.of(entry));
                return Optional.empty();
            }
            return Optional.of("Filesystem does not support POSIX or ACL owner-only restriction for " + path.getFileName());
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            return Optional.of("Could not restrict permissions on " + path.getFileName() + ": " + e.getMessage());
        }
    }

    /**
     * Resolves {@code candidate} against {@code allowedRoot}, rejecting symlinks and path traversal.
     */
    public static Path resolveSafeChildPath(Path allowedRoot, Path candidate) throws IOException {
        Objects.requireNonNull(allowedRoot, "allowedRoot must not be null");
        Objects.requireNonNull(candidate, "candidate must not be null");
        Path realRoot = allowedRoot.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path normalized = candidate.isAbsolute()
            ? candidate.normalize()
            : realRoot.resolve(candidate).normalize();
        if (!normalized.startsWith(realRoot)) {
            throw new SecurityException("Path traversal rejected outside " + realRoot);
        }
        Path cursor = realRoot;
        Path relative = realRoot.relativize(normalized);
        for (Path part : relative) {
            cursor = cursor.resolve(part);
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(cursor)) {
                throw new SecurityException("Symbolic link rejected in path: " + cursor);
            }
        }
        return normalized;
    }
}
