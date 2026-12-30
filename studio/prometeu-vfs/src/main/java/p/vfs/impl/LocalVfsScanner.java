package p.vfs.impl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.BooleanSupplier;
import p.vfs.api.VfsEntryKind;

final class LocalVfsScanner {
    static final class ChangedDuringScan extends IOException {
        ChangedDuringScan(Path path) {
            super("File changed while scanning: " + path);
        }
    }

    private final Path root;
    private final LocalVfsOptions options;
    private final LocalVfsPaths paths;
    private final Map<Path, ScannedEntry> scanned;
    private final Set<Path> staging;
    private final BooleanSupplier closing;

    LocalVfsScanner(
            Path root,
            LocalVfsOptions options,
            LocalVfsPaths paths,
            Map<Path, ScannedEntry> scanned,
            Set<Path> staging,
            BooleanSupplier closing) {
        this.root = root;
        this.options = options;
        this.paths = paths;
        this.scanned = scanned;
        this.staging = staging;
        this.closing = closing;
    }

    static boolean same(ScannedEntry a, ScannedEntry b) {
        return a != null
                && b != null
                && a.kind() == b.kind()
                && a.size() == b.size()
                && a.modified() == b.modified()
                && Objects.equals(a.key(), b.key())
                && Arrays.equals(a.digest(), b.digest());
    }

    private static VfsEntryKind kindOf(BasicFileAttributes attributes) {
        if (attributes.isSymbolicLink()) return VfsEntryKind.SYMLINK;
        if (attributes.isDirectory()) return VfsEntryKind.DIRECTORY;
        if (attributes.isRegularFile()) return VfsEntryKind.FILE;
        return VfsEntryKind.OTHER;
    }

    Map<Path, ScannedEntry> scan(boolean full, Set<Path> dirty) throws IOException {
        paths.validateRoot();
        Map<Path, ScannedEntry> result = new HashMap<>();
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    private void add(Path file, BasicFileAttributes attrs) throws IOException {
                        if (file.equals(root)
                                || staging.contains(file)
                                || options.excludes(root.relativize(file))) return;
                        VfsEntryKind kind = kindOf(attrs);
                        Path relative = root.relativize(file);
                        ScannedEntry old = scanned.get(relative);
                        String key = Objects.toString(attrs.fileKey(), null);
                        boolean unchanged =
                                old != null
                                        && old.kind() == kind
                                        && old.size() == attrs.size()
                                        && old.modified() == attrs.lastModifiedTime().toMillis()
                                        && Objects.equals(old.key(), key);
                        boolean touched = dirty.stream().anyMatch(relative::startsWith);
                        byte[] digest = null;
                        if (kind == VfsEntryKind.FILE) {
                            digest = !full && unchanged && !touched ? old.digest() : digest(file);
                        }
                        BasicFileAttributes after =
                                Files.readAttributes(
                                        file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (!attrs.equals(after)
                                && (attrs.size() != after.size()
                                        || !attrs.lastModifiedTime()
                                                .equals(after.lastModifiedTime())
                                        || !Objects.equals(attrs.fileKey(), after.fileKey())))
                            throw new ChangedDuringScan(file);
                        result.put(
                                relative,
                                new ScannedEntry(
                                        kind,
                                        attrs.size(),
                                        attrs.lastModifiedTime().toMillis(),
                                        key,
                                        digest));
                    }

                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                            throws IOException {
                        if (options.excludes(root.relativize(dir)))
                            return FileVisitResult.SKIP_SUBTREE;
                        add(dir, attrs);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                            throws IOException {
                        add(file, attrs);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException error)
                            throws IOException {
                        if (options.excludes(root.relativize(file)))
                            return FileVisitResult.CONTINUE;
                        throw error;
                    }
                });
        return result;
    }

    private byte[] digest(Path file) throws IOException {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    if (closing.getAsBoolean()) throw new IOException("VFS is closing");
                    hash.update(buffer, 0, n);
                }
            }
            return hash.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
