package p.studio.core.project;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Bridges the exclusive, directory-relative rename absent from SecureDirectoryStream. */
final class DarwinSourceNative {
    // Darwin sys/fcntl.h and sys/stdio.h.
    private static final int OPEN_WITHOUT_SYMLINKS = 0x20000000;
    private static final int OPEN_DIRECTORY_WITHOUT_SYMLINKS = 0x00100000 | OPEN_WITHOUT_SYMLINKS;
    private static final int OPEN_FILE_WITHOUT_SYMLINKS = 0x00000004 | OPEN_WITHOUT_SYMLINKS;
    // Darwin sys/acl.h and sys/errno.h.
    private static final int ACL_TYPE_EXTENDED = 0x100;
    private static final int ENOENT = 2;
    private static final int RENAME_EXCL = 0x00000004;
    private static final int EEXIST = 17;
    private static final int EXDEV = 18;
    private static final int EINVAL = 22;
    private static final int ENOTSUP = 45;
    private static final int ENOSYS = 78;
    // Darwin's 64-bit struct stat, from sys/stat.h.
    private static final long STAT_SIZE = 144;
    private static final long STAT_DEVICE = 0;
    private static final long STAT_INODE = 8;

    private DarwinSourceNative() {}

    static SourceText.Utf8 readRegular(Path path, Object key, BooleanSupplier cancelled)
            throws IOException {
        var bytes = new ByteArrayOutputStream();
        withPinnedPath(
                path,
                key,
                OPEN_FILE_WITHOUT_SYMLINKS,
                (calls, memory, fd) -> {
                    var stat = memory.allocate(STAT_SIZE, JAVA_LONG.byteAlignment());
                    if ((int) calls.stat().invokeExact(fd, stat) != 0
                            || (stat.get(JAVA_SHORT, 4) & 0170000) != 0100000)
                        throw new IOException("Pinned source is not regular");
                    var buffer = memory.allocate(8192);
                    for (; ; ) {
                        if (cancelled.getAsBoolean()) throw new CancellationException();
                        long count = (long) calls.read().invokeExact(fd, buffer, buffer.byteSize());
                        if (count < 0) throw new IOException("Pinned source read failed");
                        if (count == 0) break;
                        if (count > SourceText.MAX_BYTES - bytes.size())
                            throw new IOException("Pinned source exceeds the source limit");
                        bytes.writeBytes(buffer.asSlice(0, count).toArray(ValueLayout.JAVA_BYTE));
                    }
                });
        return SourceText.readUtf8(new ByteArrayInputStream(bytes.toByteArray()), cancelled);
    }

    static void requireSupported() {
        final var arch = System.getProperty("os.arch");
        if (!"Mac OS X".equals(System.getProperty("os.name"))
                || !("aarch64".equals(arch) || "x86_64".equals(arch))) throw unavailable();
        if (DarwinSourceCalls.CALLS == null) throw unavailable();
    }

    static void publish(
            Path parent,
            Object directoryKey,
            Path staging,
            Path destination,
            SourceRenameGuard guard)
            throws IOException {
        withPinnedPath(
                parent,
                directoryKey,
                OPEN_DIRECTORY_WITHOUT_SYMLINKS,
                (calls, memory, fd) -> rename(calls, memory, fd, staging, fd, destination, guard));
    }

    static void move(
            Path sourceParent,
            Object sourceKey,
            Path source,
            Path destinationParent,
            Object destinationKey,
            Path destination,
            SourceRenameGuard guard)
            throws IOException {
        if (sourceParent.equals(destinationParent) && sourceKey.equals(destinationKey)) {
            publish(sourceParent, sourceKey, source, destination, guard);
            return;
        }
        withPinnedPath(
                sourceParent,
                sourceKey,
                OPEN_DIRECTORY_WITHOUT_SYMLINKS,
                (calls, memory, sourceFd) ->
                        withPinnedPath(
                                destinationParent,
                                destinationKey,
                                OPEN_DIRECTORY_WITHOUT_SYMLINKS,
                                (ignored, nestedMemory, destinationFd) ->
                                        rename(
                                                calls,
                                                memory,
                                                sourceFd,
                                                source,
                                                destinationFd,
                                                destination,
                                                guard)));
    }

    private static void rename(
            DarwinSourceCalls calls,
            Arena memory,
            int sourceFd,
            Path source,
            int destinationFd,
            Path destination,
            SourceRenameGuard guard)
            throws Throwable {
        final var from = memory.allocateFrom(source.toString());
        final var to = memory.allocateFrom(destination.toString());
        final var state = memory.allocate(Linker.Option.captureStateLayout());
        guard.verify();
        if ((int) calls.rename().invokeExact(state, sourceFd, from, destinationFd, to, RENAME_EXCL)
                != 0) {
            final int errno = (int) calls.errno().get(state, 0L);
            if (errno == EEXIST) throw new FileAlreadyExistsException(destination.toString());
            if (errno == EXDEV || errno == EINVAL || errno == ENOSYS || errno == ENOTSUP)
                throw unavailable();
            throw new IOException("Exclusive source publication failed (errno " + errno + ")");
        }
    }

    static void makePrivateDirectory(Path parent, Object directoryKey, String name)
            throws IOException {
        withPinnedPath(
                parent,
                directoryKey,
                OPEN_DIRECTORY_WITHOUT_SYMLINKS,
                (calls, memory, fd) -> {
                    final var state = memory.allocate(Linker.Option.captureStateLayout());
                    if ((int) calls.mkdir().invokeExact(state, fd, memory.allocateFrom(name), 0700)
                            != 0) {
                        final int errno = (int) calls.errno().get(state, 0L);
                        if (errno != EEXIST)
                            throw new IOException("Cannot create the private Studio directory");
                    }
                });
    }

    static void requireNoExtendedAcl(Path path, Object key, boolean directory) throws IOException {
        final int flags = directory ? OPEN_DIRECTORY_WITHOUT_SYMLINKS : OPEN_FILE_WITHOUT_SYMLINKS;
        withPinnedPath(
                path,
                key,
                flags,
                (calls, memory, fd) -> {
                    final var state = memory.allocate(Linker.Option.captureStateLayout());
                    final var acl =
                            (MemorySegment)
                                    calls.getAcl().invokeExact(state, fd, ACL_TYPE_EXTENDED);
                    if (acl.address() != 0) {
                        final int ignored = (int) calls.freeAcl().invokeExact(acl);
                        throw new IOException(
                                "Private document recovery rejects extended access grants");
                    }
                    if ((int) calls.errno().get(state, 0L) != ENOENT) {
                        throw new IOException(
                                "Private document recovery could not verify access grants");
                    }
                });
    }

    private static void withPinnedPath(Path path, Object key, int flags, DarwinDirectoryCall action)
            throws IOException {
        requireSupported();
        final var calls = DarwinSourceCalls.CALLS;
        final var observed =
                Files.readAttributes(path, "unix:dev,ino,fileKey", LinkOption.NOFOLLOW_LINKS);
        if (!Objects.equals(observed.get("fileKey"), key)
                || !(observed.get("dev") instanceof Number device)
                || !(observed.get("ino") instanceof Number inode)) {
            throw new IOException("The destination directory identity changed");
        }
        try (var memory = Arena.ofConfined()) {
            final int fd =
                    (int) calls.open().invokeExact(memory.allocateFrom(path.toString()), flags);
            if (fd < 0) throw new IOException("Cannot pin the destination directory");
            try {
                final var stat = memory.allocate(STAT_SIZE, JAVA_LONG.byteAlignment());
                if ((int) calls.stat().invokeExact(fd, stat) != 0
                        || stat.get(JAVA_INT, STAT_DEVICE) != device.intValue()
                        || stat.get(JAVA_LONG, STAT_INODE) != inode.longValue()) {
                    throw new IOException("The pinned destination directory identity changed");
                }
                action.run(calls, memory, fd);
            } finally {
                calls.closeDirectory(fd);
            }
        } catch (IOException failure) {
            throw failure;
        } catch (Error failure) {
            throw failure;
        } catch (Throwable failure) {
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw new IOException("Exclusive source publication is unavailable", failure);
        }
    }

    private static UnsupportedOperationException unavailable() {
        return new UnsupportedOperationException(
                "The filesystem does not support safe exclusive source publication");
    }
}
