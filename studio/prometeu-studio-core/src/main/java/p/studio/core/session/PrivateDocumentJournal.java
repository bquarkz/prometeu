package p.studio.core.session;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import p.studio.core.project.ProjectSourceFileReader;

/** A single stable writer lock and one authoritative, atomically replaced checkpoint. */
final class PrivateDocumentJournal implements AutoCloseable {
    private static final java.util.concurrent.atomic.AtomicLong JOURNAL_IDS =
            new java.util.concurrent.atomic.AtomicLong();
    private final long journalId = JOURNAL_IDS.incrementAndGet();
    private static final Set<Object> HELD_LOCKS = new HashSet<>();
    private static final String DIRECTORY = ".studio";
    static final String CURRENT = "document-recovery-v1.bin";
    private static final String LOCK = "document-recovery.lock";
    private static final Set<java.nio.file.attribute.PosixFilePermission> PRIVATE =
            PosixFilePermissions.fromString("rw-------");
    private static final Set<java.nio.file.attribute.PosixFilePermission> FOREIGN_DIRECTORY_WRITE =
            Set.of(
                    java.nio.file.attribute.PosixFilePermission.GROUP_WRITE,
                    java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE);

    enum Phase {
        BEFORE_STUDIO_CREATE,
        WRITING,
        BEFORE_FILE_FORCE,
        BEFORE_RENAME,
        AFTER_RENAME,
        AFTER_DIRECTORY_FORCE,
        AFTER_RETIREMENT
    }

    @FunctionalInterface
    interface Fault {
        void at(Phase phase) throws IOException;
    }

    private final Path project;
    private final Object rootKey;
    private final Fault fault;
    private Object studioKey;
    private UserPrincipal owner;
    private FileChannel lockChannel;
    private FileLock lock;
    private Object lockKey;
    private boolean registered;

    PrivateDocumentJournal(Path project, Fault fault) throws IOException {
        this(
                new ProjectSourceFileReader(project)
                        .rootAnchor()
                        .orElseThrow(PrivateDocumentJournal::unavailable),
                fault);
    }

    PrivateDocumentJournal(ProjectSourceFileReader.Root anchor, Fault fault) throws IOException {
        this.project = anchor.path();
        this.rootKey = anchor.key();
        this.fault = fault;
        try {
            withRoot(
                    this.project.getRoot(),
                    root -> {
                        owner = attributes(root, name(".")).owner();
                        final Path studio = name(DIRECTORY);
                        try {
                            studioDirectoryKey(root);
                        } catch (NoSuchFileException missing) {
                            fault.at(Phase.BEFORE_STUDIO_CREATE);
                            ProjectSourceFileReader.createPrivateStudioDirectory(
                                    this.project, rootKey);
                        }
                        studioKey = studioDirectoryKey(root);
                        try (var directory = root.newDirectoryStream(studio, NOFOLLOW_LINKS)) {
                            verifyDirectory(directory, studioKey);
                            acquire(directory);
                            verify(root, directory);
                            force(root);
                        }
                        return null;
                    });
        } catch (IOException | RuntimeException failure) {
            try {
                close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private void acquire(SecureDirectoryStream<Path> directory) throws IOException {
        final Path path = name(LOCK);
        synchronized (HELD_LOCKS) {
            try {
                try (var created =
                        channel(directory, path, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS))) {
                    created.force(true);
                    RecoveryJournalIoEvent.emit(journalId, "lock-force", 0);
                }
            } catch (FileAlreadyExistsException exists) {
                // All writers open the same inode, even after an interrupted process.
            }
            lockKey = privateFileKey(directory, path);
            registered = HELD_LOCKS.add(lockKey);
            if (!registered) throw unavailable();
            lockChannel = channel(directory, path, Set.of(WRITE, NOFOLLOW_LINKS));
            lock = lockChannel.tryLock();
            if (lock == null || !lockKey.equals(privateFileKey(directory, path)))
                throw unavailable();
        }
    }

    byte[] read(int limit) throws IOException {
        return withJournal((root, directory) -> {
            final Path path = name(CURRENT);
            final Object key;
            try {
                key = privateFileKey(directory, path);
            } catch (NoSuchFileException missing) {
                verify(root, directory);
                return null;
            }
            try (var file = channel(directory, path, Set.of(READ, NOFOLLOW_LINKS))) {
                final long size = file.size();
                if (size <= 0 || size > limit) throw unavailable();
                final var content = ByteBuffer.allocate((int) size);
                while (content.hasRemaining()) {
                    if (file.read(content) < 0) throw unavailable();
                }
                if (file.size() != size || !key.equals(privateFileKey(directory, path)))
                    throw unavailable();
                verify(root, directory);
                return content.array();
            }
        });
    }

    String identity() {
        return project.getFileSystem().provider().getClass().getName() + ":" + rootKey;
    }

    private record Stage(Path path, Object key) {}

    void publish(byte[] content) throws IOException {
        withJournal((root, directory) -> {
            final Path current = name(CURRENT);
            Stage stage = null;
            Stage rollback = null;
            boolean renamed = false;
            boolean durable = false;
            try {
                stage = stage(directory, content);
                rollback = preserveCurrent(directory, current);
                verify(root, directory);
                if (!stage.key().equals(privateFileKey(directory, stage.path())))
                    throw unavailable();
                fault.at(Phase.BEFORE_RENAME);
                directory.move(stage.path(), directory, current);
                RecoveryJournalIoEvent.emit(journalId, "publish-rename", 0);
                renamed = true;
                fault.at(Phase.AFTER_RENAME);
                force(directory);
                verify(root, directory);
                fault.at(Phase.AFTER_DIRECTORY_FORCE);
                if (!stage.key().equals(privateFileKey(directory, current))) throw unavailable();
                durable = true;
            } catch (IOException | RuntimeException failure) {
                if (renamed && !durable) {
                    try {
                        restorePrevious(root, directory, current, stage, rollback);
                        rollback = null;
                    } catch (IOException | RuntimeException restorationFailure) {
                        failure.addSuppressed(restorationFailure);
                        // Preserve the private predecessor for diagnosis. Startup reads CURRENT
                        // only.
                        rollback = null;
                    }
                }
                throw failure;
            } finally {
                removeStage(directory, stage);
                removeStage(directory, rollback);
            }
            try {
                fault.at(Phase.AFTER_RETIREMENT);
            } catch (IOException ignored) {
                // Publication is already durable and the previous candidate has been retired.
            }
            return null;
        });
    }

    private Stage stage(SecureDirectoryStream<Path> directory, byte[] content) throws IOException {
        final Path path = stageName();
        Stage stage = null;
        try (var file = channel(directory, path, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS))) {
            stage = new Stage(path, privateFileKey(directory, path));
            fault.at(Phase.WRITING);
            final var bytes = ByteBuffer.wrap(content);
            while (bytes.hasRemaining()) {
                int written = file.write(bytes);
                RecoveryJournalIoEvent.emit(journalId, "stage-write", written);
            }
            fault.at(Phase.BEFORE_FILE_FORCE);
            file.force(true);
            RecoveryJournalIoEvent.emit(journalId, "stage-force", 0);
            return stage;
        } catch (IOException | RuntimeException failure) {
            removeStage(directory, stage);
            throw failure;
        }
    }

    private Stage preserveCurrent(SecureDirectoryStream<Path> directory, Path current)
            throws IOException {
        final Object key;
        try {
            key = privateFileKey(directory, current);
        } catch (NoSuchFileException missing) {
            return null;
        }
        final Path path = stageName();
        Stage rollback = null;
        try (var original = channel(directory, current, Set.of(READ, NOFOLLOW_LINKS));
                var backup = channel(directory, path, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS))) {
            rollback = new Stage(path, privateFileKey(directory, path));
            final long size = original.size();
            if (size <= 0 || size > DocumentCheckpoint.MAX_BYTES) throw unavailable();
            long copied = 0;
            while (copied < size) {
                final long count = original.transferTo(copied, size - copied, backup);
                if (count <= 0) throw unavailable();
                RecoveryJournalIoEvent.emit(journalId, "rollback-transfer", count);
                copied += count;
            }
            if (!key.equals(privateFileKey(directory, current))) throw unavailable();
            backup.force(true);
            RecoveryJournalIoEvent.emit(journalId, "rollback-force", 0);
            // An unconfirmed rename must have a recoverable predecessor even if its own force
            // fails.
            force(directory);
            return rollback;
        } catch (IOException | RuntimeException failure) {
            removeStage(directory, rollback);
            throw failure;
        }
    }

    private void restorePrevious(
            SecureDirectoryStream<Path> root,
            SecureDirectoryStream<Path> directory,
            Path current,
            Stage replaced,
            Stage rollback)
            throws IOException {
        verify(root, directory);
        if (!replaced.key().equals(privateFileKey(directory, current))) throw unavailable();
        if (rollback == null) {
            directory.deleteFile(current);
            RecoveryJournalIoEvent.emit(journalId, "restore-delete", 0);
        } else {
            if (!rollback.key().equals(privateFileKey(directory, rollback.path())))
                throw unavailable();
            directory.move(rollback.path(), directory, current);
            RecoveryJournalIoEvent.emit(journalId, "restore-rename", 0);
        }
        force(directory);
        verify(root, directory);
    }

    private void removeStage(SecureDirectoryStream<Path> directory, Stage stage) {
        if (stage == null) return;
        try {
            if (stage.key().equals(privateFileKey(directory, stage.path()))) {
                directory.deleteFile(stage.path());
                RecoveryJournalIoEvent.emit(journalId, "retire-delete", 0);
            }
        } catch (IOException ignored) {
            // Staging files never participate in recovery, including after interrupted retirement.
        }
    }

    private Path stageName() {
        return name(".document-recovery-" + UUID.randomUUID());
    }

    private <T> T withJournal(JournalOperation<T> operation) throws IOException {
        return withRoot(
                project.getRoot(),
                root -> {
                    try (var directory = root.newDirectoryStream(name(DIRECTORY), NOFOLLOW_LINKS)) {
                        verify(root, directory);
                        return operation.run(root, directory);
                    }
                });
    }

    private void verify(SecureDirectoryStream<Path> root, SecureDirectoryStream<Path> directory)
            throws IOException {
        verifyDirectory(root, rootKey);
        if (!attributes(root, name(".")).owner().equals(owner)) throw unavailable();
        if (!studioKey.equals(studioDirectoryKey(root))) throw unavailable();
        verifyDirectory(directory, studioKey);
        if (lock == null
                || !lock.isValid()
                || !lockKey.equals(privateFileKey(directory, name(LOCK)))) {
            throw unavailable();
        }
    }

    private <T> T withRoot(Path filesystemRoot, RootOperation<T> operation) throws IOException {
        try (var raw = Files.newDirectoryStream(filesystemRoot)) {
            if (!(raw instanceof SecureDirectoryStream<Path> secure)) throw unavailable();
            return descend(secure, 0, operation);
        }
    }

    private <T> T descend(
            SecureDirectoryStream<Path> directory, int depth, RootOperation<T> operation)
            throws IOException {
        if (depth == project.getNameCount()) {
            verifyDirectory(directory, rootKey);
            return operation.run(directory);
        }
        final Path next = project.getName(depth);
        final var key = directoryKey(directory, next);
        try (var child = directory.newDirectoryStream(next, NOFOLLOW_LINKS)) {
            verifyDirectory(child, key);
            final T result = descend(child, depth + 1, operation);
            if (!key.equals(directoryKey(directory, next))) throw unavailable();
            return result;
        }
    }

    private Object privateFileKey(SecureDirectoryStream<Path> directory, Path file)
            throws IOException {
        final var attrs = attributes(directory, file);
        if (!attrs.isRegularFile()
                || !attrs.owner().equals(owner)
                || !attrs.permissions().equals(PRIVATE)
                || attrs.fileKey() == null) throw unavailable();
        // Never open another descriptor for the lock inode. On POSIX, closing one
        // in this process can release an existing writer's advisory lock.
        if (!file.equals(name(LOCK))) {
            if (attrs.fileKey().equals(lockKey)) throw unavailable();
            ProjectSourceFileReader.verifyPrivateRecoveryAccess(
                    project.resolve(DIRECTORY).resolve(file), attrs.fileKey(), false);
        }
        return attrs.fileKey();
    }

    private Object directoryKey(SecureDirectoryStream<Path> directory, Path path)
            throws IOException {
        final var attrs = attributes(directory, path);
        if (!attrs.isDirectory() || attrs.fileKey() == null) throw unavailable();
        return attrs.fileKey();
    }

    private Object studioDirectoryKey(SecureDirectoryStream<Path> root) throws IOException {
        final var attrs = attributes(root, name(DIRECTORY));
        if (!attrs.isDirectory()
                || attrs.fileKey() == null
                || !attrs.owner().equals(owner)
                || attrs.permissions().stream().anyMatch(FOREIGN_DIRECTORY_WRITE::contains))
            throw unavailable();
        ProjectSourceFileReader.verifyPrivateRecoveryAccess(
                project.resolve(DIRECTORY), attrs.fileKey(), true);
        return attrs.fileKey();
    }

    private void verifyDirectory(SecureDirectoryStream<Path> directory, Object key)
            throws IOException {
        final var view = directory.getFileAttributeView(PosixFileAttributeView.class);
        if (view == null) throw unavailable();
        final var attrs = view.readAttributes();
        if (!attrs.isDirectory() || !key.equals(attrs.fileKey())) throw unavailable();
    }

    private PosixFileAttributes attributes(SecureDirectoryStream<Path> directory, Path name)
            throws IOException {
        final var view =
                directory.getFileAttributeView(name, PosixFileAttributeView.class, NOFOLLOW_LINKS);
        if (view == null) throw unavailable();
        return view.readAttributes();
    }

    private FileChannel channel(
            SecureDirectoryStream<Path> directory,
            Path name,
            Set<? extends java.nio.file.OpenOption> options)
            throws IOException {
        final var raw =
                directory.newByteChannel(
                        name, options, PosixFilePermissions.asFileAttribute(PRIVATE));
        if (raw instanceof FileChannel file) {
            RecoveryJournalIoEvent.emit(
                    journalId, options.contains(CREATE_NEW) ? "create-open" : "open", 0);
            return file;
        }
        raw.close();
        throw unavailable();
    }

    private void force(SecureDirectoryStream<Path> directory) throws IOException {
        try (var file = channel(directory, name("."), Set.of(READ, NOFOLLOW_LINKS))) {
            file.force(true);
            RecoveryJournalIoEvent.emit(journalId, "directory-force", 0);
        }
    }

    private Path name(String name) {
        return project.getFileSystem().getPath(name);
    }

    private static IOException unavailable() {
        return new IOException("Private document recovery is unavailable");
    }

    @Override
    public void close() throws IOException {
        try {
            if (lockChannel != null) lockChannel.close();
        } finally {
            synchronized (HELD_LOCKS) {
                if (registered) HELD_LOCKS.remove(lockKey);
                registered = false;
            }
        }
    }

    @FunctionalInterface
    private interface RootOperation<T> {
        T run(SecureDirectoryStream<Path> root) throws IOException;
    }

    @FunctionalInterface
    private interface JournalOperation<T> {
        T run(SecureDirectoryStream<Path> root, SecureDirectoryStream<Path> directory)
                throws IOException;
    }
}
