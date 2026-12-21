package p.studio.document.impl;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.Optional;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.Draft;
import p.studio.document.api.DraftStore;

/** Durable drafts stored independently of the project and session. */
public final class FileDraftStore implements DraftStore {
    private static final int LIMIT = 32 * 1024 * 1024;
    private final Path directory;

    public FileDraftStore(Path directory) {
        this.directory = directory;
    }

    private Path file(DocumentKey key) {
        var encoder = Base64.getUrlEncoder().withoutPadding();
        var origin = encoder.encodeToString(key.origin().getBytes(StandardCharsets.UTF_8));
        var path = encoder.encodeToString(key.path().toString().getBytes(StandardCharsets.UTF_8));
        // Split encoded names to stay below common per-component limits.
        var result = directory.resolve(origin);
        while (path.length() > 120) {
            result = result.resolve(path.substring(0, 120));
            path = path.substring(120);
        }
        return result.resolve(path + ".draft");
    }

    private static byte[] readBytes(DataInputStream input) throws IOException {
        int size = input.readInt();
        if (size == -1) return null;
        if (size < 0 || size > LIMIT) throw new IOException("Invalid draft field length");
        var bytes = input.readNBytes(size);
        if (bytes.length != size) throw new IOException("Truncated draft");
        return bytes;
    }

    private static void writeBytes(DataOutputStream output, byte[] bytes) throws IOException {
        if (bytes == null) {
            output.writeInt(-1);
            return;
        }
        if (bytes.length > LIMIT) throw new IOException("Draft exceeds limit");
        output.writeInt(bytes.length);
        output.write(bytes);
    }

    @Override
    public synchronized java.util.List<DocumentKey> list() throws IOException {
        if (!SecureDraftFiles.exists(directory)) return java.util.List.of();
        verifyPrivate(directory);
        var result = new java.util.ArrayList<DocumentKey>();
        {
            for (var file : SecureDraftFiles.list(directory)) {
                verifyPrivate(file.getParent());
                verifyDraftFile(file);
                var relative = directory.relativize(file);
                if (relative.getNameCount() < 2) throw new IOException("Invalid draft location");
                var encoded = new StringBuilder();
                for (int i = 1; i < relative.getNameCount(); i++)
                    encoded.append(relative.getName(i));
                encoded.setLength(encoded.length() - ".draft".length());
                try {
                    var decoder = Base64.getUrlDecoder();
                    var origin =
                            new String(
                                    decoder.decode(relative.getName(0).toString()),
                                    StandardCharsets.UTF_8);
                    var path =
                            new String(decoder.decode(encoded.toString()), StandardCharsets.UTF_8);
                    result.add(new DocumentKey(origin, Path.of(path)));
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("Invalid draft location", invalid);
                }
            }
        }
        return java.util.List.copyOf(result);
    }

    @Override
    public synchronized Optional<Draft> load(DocumentKey key) throws IOException {
        var path = file(key);
        if (!SecureDraftFiles.exists(path)) return Optional.empty();
        verifyPrivate(path.getParent());
        var expectedKey = verifyDraftFile(path);
        try (var input = new DataInputStream(PrivateStorage.read(path, expectedKey))) {
            int version = input.readInt();
            if (version != 0x50445232 && version != 0x50445233)
                throw new IOException("Invalid draft format");
            var text = readBytes(input);
            var base = readBytes(input);
            var pending = readBytes(input);
            var receipt = readBytes(input);
            var fileKey = readBytes(input);
            var copy = version == 0x50445233 ? readBytes(input) : null;
            if (text == null || base == null || input.read() != -1)
                throw new IOException("Invalid draft");
            return Optional.of(
                    new Draft(
                            new String(text, StandardCharsets.UTF_8),
                            base,
                            pending,
                            receipt,
                            fileKey == null ? null : new String(fileKey, StandardCharsets.UTF_8),
                            copy == null
                                    ? null
                                    : Path.of(new String(copy, StandardCharsets.UTF_8))));
        }
    }

    @Override
    public synchronized void save(DocumentKey key, Draft draft) throws IOException {
        var target = file(key);
        createPrivateDirectories(target.getParent());
        verifyPrivate(target.getParent());
        var bytes = new java.io.ByteArrayOutputStream();
        try (var output = new DataOutputStream(bytes)) {
            output.writeInt(0x50445233);
            writeBytes(output, draft.text().getBytes(StandardCharsets.UTF_8));
            writeBytes(output, draft.base());
            writeBytes(output, draft.pending());
            writeBytes(output, draft.receipt());
            writeBytes(
                    output,
                    draft.baseFileKey() == null
                            ? null
                            : draft.baseFileKey().getBytes(StandardCharsets.UTF_8));
            writeBytes(
                    output,
                    draft.copyDestination() == null
                            ? null
                            : draft.copyDestination().toString().getBytes(StandardCharsets.UTF_8));
        }
        SecureDraftFiles.replace(target, bytes.toByteArray());
    }

    private static Object verifyDraftFile(Path path) throws IOException {
        var attributes =
                Files.readAttributes(
                        path,
                        java.nio.file.attribute.BasicFileAttributes.class,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS);
        if (attributes.fileKey() == null) throw new IOException("Draft identity unavailable");
        PrivateStorage.verify(path, attributes.fileKey(), false);
        if (!Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Draft must be a regular file: " + path);
        final java.util.Set<java.nio.file.attribute.PosixFilePermission> permissions;
        try {
            permissions =
                    Files.getPosixFilePermissions(path, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        } catch (UnsupportedOperationException unsupported) {
            throw new IOException("Private POSIX draft storage is unavailable", unsupported);
        }
        if (permissions.stream()
                .anyMatch(permission ->
                        permission.name().startsWith("GROUP_")
                                || permission.name().startsWith("OTHERS_")))
            throw new IOException("Draft file must be private: " + path);
        return attributes.fileKey();
    }

    private void verifyPrivate(Path parent) throws IOException {
        var root = directory.toAbsolutePath().normalize();
        var current = parent.toAbsolutePath().normalize();
        while (current.startsWith(root)) {
            if (Files.isSymbolicLink(current))
                throw new IOException("Draft directory must not be a symbolic link");
            var attributes =
                    Files.readAttributes(
                            current,
                            java.nio.file.attribute.BasicFileAttributes.class,
                            java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() || attributes.fileKey() == null)
                throw new IOException("Draft directory identity unavailable");
            PrivateStorage.verify(current, attributes.fileKey(), true);
            final java.util.Set<java.nio.file.attribute.PosixFilePermission> permissions;
            try {
                permissions = Files.getPosixFilePermissions(current);
            } catch (UnsupportedOperationException unsupported) {
                throw new IOException("Private POSIX draft storage is unavailable", unsupported);
            }
            if (permissions.stream()
                    .anyMatch(permission ->
                            permission.name().startsWith("GROUP_")
                                    || permission.name().startsWith("OTHERS_")))
                throw new IOException("Draft directory must be private: " + current);
            if (current.equals(root)) break;
            current = current.getParent();
        }
    }

    static void createPrivateDirectories(Path path) throws IOException {
        if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Draft directory is not a directory");
            return;
        }
        var parent = path.getParent();
        if (parent == null) throw new IOException("No parent for draft directory");
        createPrivateDirectories(parent);
        PrivateStorage.createDirectory(parent, path.getFileName().toString());
    }

    private static void syncDirectory(Path directory) throws IOException {
        try (var channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    @Override
    public synchronized void remove(DocumentKey key) throws IOException {
        var path = file(key);
        if (!SecureDraftFiles.exists(path)) return;
        verifyPrivate(path.getParent());
        verifyDraftFile(path);
        SecureDraftFiles.delete(path);
    }
}
