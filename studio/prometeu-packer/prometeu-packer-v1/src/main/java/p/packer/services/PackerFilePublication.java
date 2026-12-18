package p.packer.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFileAttributeView;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import p.packer.messages.PublishWorkspaceFilesRequest;

/** Roll forward only after the durable commit marker. Every shared reader recovers first. */
final class PackerFilePublication {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ConcurrentMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();
    private static final ConcurrentMap<Path, Long> EPOCHS = new ConcurrentHashMap<>();

    static long epoch(Path root) {
        try {
            return EPOCHS.getOrDefault(root.toRealPath(), 0L);
        } catch (Exception e) {
            return 0L;
        }
    }

    record File(String path, String before, String after, String object) {}

    record Journal(List<File> files, PublishWorkspaceFilesRequest.BankRename rename) {
        Journal(List<File> files) {
            this(files, null);
        }
    }

    static <T> T guarded(Path project, Callable<T> work) throws Exception {
        Files.createDirectories(project);
        Path root = project.toRealPath();
        Path home = contained(root, ".studio/asset-transactions");
        Files.createDirectories(home);
        var monitor = LOCKS.computeIfAbsent(root, ignored -> new ReentrantLock());
        monitor.lockInterruptibly();
        try {
            try (var channel =
                            FileChannel.open(
                                    contained(root, ".studio/asset-transactions/.lock"),
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.WRITE);
                    var lock = channel.lock()) {
                try (var dirs = Files.list(home)) {
                    for (Path dir : dirs.filter(Files::isDirectory).sorted().toList()) {
                        if (Files.isSymbolicLink(dir))
                            throw new IllegalStateException("Journal cannot be a symlink");
                        if (Files.exists(dir.resolve("commit"))
                                && !Files.exists(dir.resolve("done"))) {
                            flush(dir.resolve("recovered"), new byte[] {1});
                            apply(root, dir);
                        }
                    }
                }
                return work.call();
            }
        } finally {
            monitor.unlock();
        }
    }

    static void publish(PublishWorkspaceFilesRequest request) throws Exception {
        Path root = request.project().rootPath().toRealPath();
        Path dir = contained(root, ".studio/asset-transactions/" + request.transactionId());
        if (Files.exists(dir.resolve("commit"))) {
            if (!Files.exists(dir.resolve("done"))) apply(root, dir);
            return;
        }
        var rename = request.rename();
        if (rename != null) {
            var source = contained(root, rename.from());
            var target = contained(root, rename.to());
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
                throw new FileAlreadyExistsException(target.toString());
            verifyManifest(root, source, rename, null);
        }
        Files.createDirectories(dir);
        List<File> files = new ArrayList<>();
        int index = 0;
        for (var edit : request.edits()) {
            Path destination = contained(root, edit.path());
            Path original = destination;
            if (rename != null) {
                Path target = root.resolve(rename.to());
                if (destination.startsWith(root.resolve(rename.from()))
                        || destination.equals(target)
                        || (destination.equals(target.resolve("asset.json"))
                                && (edit.content() == null
                                        || !rename.manifestSha256().equals(edit.beforeSha256()))))
                    throw new IllegalArgumentException("Invalid file edit during bank rename");
                if (destination.startsWith(target))
                    original =
                            contained(
                                    root,
                                    Path.of(rename.from())
                                            .resolve(target.relativize(destination))
                                            .toString());
            }
            String actual = Files.exists(original) ? hash(Files.readAllBytes(original)) : null;
            if (!Objects.equals(actual, edit.beforeSha256()))
                throw new IllegalStateException("Publication input changed: " + edit.path());
            byte[] content = edit.content();
            String object = content == null ? null : "object-" + index++;
            if (content != null) flush(dir.resolve(object), content);
            files.add(
                    new File(edit.path(), actual, content == null ? null : hash(content), object));
        }
        flush(dir.resolve("manifest.json"), JSON.writeValueAsBytes(new Journal(files, rename)));
        if (Thread.currentThread().isInterrupted())
            throw new CancellationException("Cancelled before asset commit");
        flush(dir.resolve("commit"), new byte[] {1});
        syncDirectory(dir);
        // Publication is irrevocable here. Ignore interruption until the complete state is visible.
        boolean interrupted = Thread.interrupted();
        try {
            apply(root, dir);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void apply(Path root, Path dir) throws Exception {
        var journal = JSON.readValue(dir.resolve("manifest.json").toFile(), Journal.class);
        var rename = journal.rename();
        if (rename != null) {
            var source = contained(root, rename.from());
            var target = contained(root, rename.to());
            if (Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
                verifyManifest(root, source, rename, null);
                Files.move(source, target);
            } else {
                String manifestPath = rename.to() + "/asset.json";
                String updatedHash =
                        journal.files().stream()
                                .filter(file -> file.path().equals(manifestPath))
                                .map(File::after)
                                .findFirst()
                                .orElse(null);
                verifyManifest(root, target, rename, updatedHash);
            }
            syncDirectory(target.getParent());
        }
        for (var file : journal.files()) {
            Path destination = contained(root, file.path());
            if (file.after() == null) {
                if (Files.deleteIfExists(destination)) syncDirectory(destination.getParent());
            } else {
                byte[] bytes = Files.readAllBytes(dir.resolve(file.object()));
                if (!hash(bytes).equals(file.after()))
                    throw new IllegalStateException("Corrupt publication object: " + file.path());
                Files.createDirectories(destination.getParent());
                if (Files.exists(destination)
                        && hash(Files.readAllBytes(destination)).equals(file.after())) continue;
                Path temporary =
                        Files.createTempFile(destination.getParent(), ".asset-publish-", ".tmp");
                try {
                    flush(temporary, bytes);
                    if (Files.exists(destination)
                            && Files.getFileAttributeView(destination, PosixFileAttributeView.class)
                                    != null)
                        Files.setPosixFilePermissions(
                                temporary, Files.getPosixFilePermissions(destination));
                    Files.move(
                            temporary,
                            destination,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temporary);
                }
                syncDirectory(destination.getParent());
            }
        }
        flush(dir.resolve("done"), new byte[] {1});
        syncDirectory(dir);
        EPOCHS.merge(root, 1L, Long::sum);
    }

    private static void verifyManifest(
            Path root,
            Path bank,
            PublishWorkspaceFilesRequest.BankRename rename,
            String updatedHash)
            throws Exception {
        Path manifest = contained(root, root.relativize(bank.resolve("asset.json")).toString());
        String actual = hash(Files.readAllBytes(manifest));
        if (!actual.equals(rename.manifestSha256()) && !actual.equals(updatedHash))
            throw new IllegalStateException("Bank changed: " + bank);
    }

    static Path contained(Path root, String relative) throws Exception {
        Path candidate = root.resolve(relative).normalize();
        if (!candidate.startsWith(root) || candidate.equals(root))
            throw new IllegalArgumentException("Path escapes project");
        Path part = root;
        for (Path element : root.relativize(candidate)) {
            part = part.resolve(element);
            if (Files.isSymbolicLink(part))
                throw new IllegalArgumentException("Symbolic link in publication path: " + part);
        }
        return candidate;
    }

    static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void flush(Path path, byte[] bytes) throws Exception {
        try (var channel =
                FileChannel.open(
                        path,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE)) {
            var buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }

    private static void syncDirectory(Path path) throws Exception {
        try (var channel = FileChannel.open(path, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }
}
