package p.studio.core.session;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.UUID;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentPublisher;
import p.studio.document.api.Publication;
import p.studio.document.api.PublicationJournal;
import p.studio.document.api.PublicationStatus;
import p.vfs.api.VfsEntry;
import p.vfs.impl.LocalVfs;

/** Publishes existing Scene files through the project VFS, with conservative recovery semantics. */
final class ProjectSceneDocumentPublisher implements DocumentPublisher {
    private final LocalVfs vfs;
    private final Path projectRoot;

    ProjectSceneDocumentPublisher(LocalVfs vfs, Path projectRoot) {
        this.vfs = vfs;
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    private static void requireScene(DocumentKey key) throws IOException {
        if (!handles(key.path())) throw new IOException("Expected a Scene document path");
    }

    static boolean handles(Path path) {
        return path.getNameCount() == 2
                && path.getName(0).toString().equals("scenes")
                && path.getFileName().toString().endsWith(".json");
    }

    @Override
    public byte[] prepare(DocumentKey key, VfsEntry expected, byte[] base, byte[] bytes)
            throws IOException {
        requireScene(key);
        if (expected == null || base == null || bytes == null)
            throw new IOException("Missing Scene baseline");
        return UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
    }

    @Override
    public Publication publish(
            DocumentKey key,
            VfsEntry expected,
            byte[] base,
            byte[] bytes,
            byte[] receipt,
            PublicationJournal journal)
            throws IOException {
        requireScene(key);
        var observed = vfs.refresh();
        var entry = observed.entries().get(key.path());
        if (observed.degraded()
                || entry == null
                || expected == null
                || !entry.id().equals(expected.id())
                || entry.revision() != expected.revision())
            return new Publication(PublicationStatus.CONFLICT);
        if (!Arrays.equals(base, vfs.read(key.path())))
            return new Publication(PublicationStatus.CONFLICT);
        // A crash after journaling but before publication remains uncertain; never retry
        // implicitly.
        journal.record(receipt);
        try {
            var result = vfs.write(key.path(), expected.revision(), bytes);
            return new Publication(
                    switch (result.status()) {
                        case APPLIED ->
                                durable(key, bytes, result.snapshot().entries().get(key.path()))
                                        ? PublicationStatus.APPLIED
                                        : PublicationStatus.UNCERTAIN;
                        case CONFLICT, NOT_FOUND, ALREADY_EXISTS -> PublicationStatus.CONFLICT;
                        case UNCERTAIN -> PublicationStatus.UNCERTAIN;
                        default -> PublicationStatus.FAILED;
                    });
        } catch (IOException | RuntimeException error) {
            return new Publication(PublicationStatus.UNCERTAIN);
        }
    }

    private boolean durable(DocumentKey key, byte[] bytes, VfsEntry published) throws IOException {
        if (published == null || published.fileKey() == null) return false;
        var directory = projectRoot.resolve("scenes");
        var file = projectRoot.resolve(key.path());
        var beforeDirectory =
                Files.readAttributes(
                        directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var beforeFile =
                Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!beforeDirectory.isDirectory()
                || !beforeFile.isRegularFile()
                || beforeDirectory.fileKey() == null
                || beforeFile.fileKey() == null
                || !published.fileKey().equals(String.valueOf(beforeFile.fileKey()))) return false;
        try (var channel =
                FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            channel.force(true);
        }
        try (var channel =
                FileChannel.open(directory, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            channel.force(true);
        }
        var afterDirectory =
                Files.readAttributes(
                        directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var afterFile =
                Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!beforeDirectory.fileKey().equals(afterDirectory.fileKey())
                || !beforeFile.fileKey().equals(afterFile.fileKey())) return false;
        var snapshot = vfs.refresh();
        var current = snapshot.entries().get(key.path());
        return !snapshot.degraded()
                && current != null
                && current.id().equals(published.id())
                && current.revision() == published.revision()
                && Arrays.equals(bytes, vfs.read(key.path()));
    }

    @Override
    public Publication reconcile(DocumentKey key, byte[] receipt) throws IOException {
        requireScene(key);
        // VFS does not yet expose durable publication evidence sufficient to prove completion.
        return new Publication(PublicationStatus.UNCERTAIN);
    }
}
