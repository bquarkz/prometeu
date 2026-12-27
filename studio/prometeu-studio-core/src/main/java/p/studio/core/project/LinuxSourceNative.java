package p.studio.core.project;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** Linux descriptor-relative operations. Unsupported kernels and filesystems fail closed. */
final class LinuxSourceNative {
    private static final long SYS_OPENAT2 = 437;
    private static final int AT_FDCWD = -100;
    private static final long OPEN_FLAGS = 0x80000 | 0x800; // O_CLOEXEC | O_NONBLOCK
    private static final long PIN_PATH_FLAGS = 0x80000 | 0x200000; // O_CLOEXEC | O_PATH
    private static final long RESOLVE_NO_SYMLINKS = 0x04;
    private static final long FS_IOC_GETFLAGS = 0x80086601L;
    private static final long FS_IOC_FSGETXATTR = 0x801c581fL;
    private static final int FS_EXTENT_FL = 0x80000;
    private static volatile LinuxSourceCalls calls;

    private LinuxSourceNative() {}

    static SourceText.Utf8 readRegular(Path path, Object key, BooleanSupplier cancelled)
            throws IOException {
        var content = new AtomicReference<SourceText.Utf8>();
        withPinned(
                path,
                key,
                PIN_PATH_FLAGS,
                (arena, fd) -> {
                    var handle = Path.of("/proc/self/fd/" + fd);
                    if (!Files.isRegularFile(handle))
                        throw new IOException("Pinned source is not regular");
                    try (var input = Files.newInputStream(handle)) {
                        content.set(SourceText.readUtf8(input, cancelled));
                    }
                });
        return content.get();
    }

    static void requireSupported() {
        var arch = System.getProperty("os.arch");
        if (!("aarch64".equals(arch) || "amd64".equals(arch) || "x86_64".equals(arch)))
            throw unavailable();
        if (calls == null) {
            synchronized (LinuxSourceNative.class) {
                if (calls == null) calls = LinuxSourceCalls.load();
            }
        }
        if (calls == null) throw unavailable();
    }

    static void publish(
            Path parent, Object key, Path source, Path destination, SourceRenameGuard guard)
            throws IOException {
        withPinned(parent, key, (arena, fd) -> rename(arena, fd, source, fd, destination, guard));
    }

    static void move(
            Path fromParent,
            Object fromKey,
            Path source,
            Path toParent,
            Object toKey,
            Path destination,
            SourceRenameGuard guard)
            throws IOException {
        withPinned(
                fromParent,
                fromKey,
                (arena, fromFd) ->
                        withPinned(
                                toParent,
                                toKey,
                                (nested, toFd) ->
                                        rename(arena, fromFd, source, toFd, destination, guard)));
    }

    private static void rename(
            Arena arena,
            int fromFd,
            Path source,
            int toFd,
            Path destination,
            SourceRenameGuard guard)
            throws Throwable {
        var state = arena.allocate(Linker.Option.captureStateLayout());
        guard.verify();
        if ((int)
                        calls.rename()
                                .invokeExact(
                                        state,
                                        fromFd,
                                        arena.allocateFrom(source.toString()),
                                        toFd,
                                        arena.allocateFrom(destination.toString()),
                                        1)
                != 0) {
            int errno = (int) calls.errno().get(state, 0L);
            if (errno == 17) throw new FileAlreadyExistsException(destination.toString());
            if (errno == 18 || errno == 22 || errno == 38 || errno == 95) throw unavailable();
            throw new IOException("Exclusive source publication failed (errno " + errno + ")");
        }
    }

    static void makePrivateDirectory(Path parent, Object key, String name) throws IOException {
        withPinned(
                parent,
                key,
                (arena, fd) -> {
                    try {
                        Files.createDirectory(
                                Path.of("/proc/self/fd/" + fd).resolve(name),
                                PosixFilePermissions.asFileAttribute(
                                        PosixFilePermissions.fromString("rwx------")));
                    } catch (FileAlreadyExistsException exists) {
                        // The caller verifies the existing directory and its identity.
                    } catch (NoSuchFileException missingProc) {
                        throw unavailable();
                    }
                });
    }

    static void requireNoExtendedAcl(Path path, Object key) throws IOException {
        withPinned(path, key, (arena, fd) -> checkAttributes(arena, fd, false));
    }

    static SourceFileMetadata.Observation inspect(
            Path path, Object key, long inode, BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException();
        try {
            withPinned(
                    path,
                    Objects.requireNonNull(key),
                    (arena, fd) -> {
                        var attributes = readProcAttributes(fd, "unix:ino");
                        if (!(attributes.get("ino") instanceof Number observed)
                                || observed.longValue() != inode)
                            throw new IOException("Source file identity changed");
                        checkAttributes(arena, fd, true);
                    });
        } catch (UnsupportedOperationException unavailable) {
            throw new SourceFileMetadata.Unavailable("Linux metadata inspection is unavailable");
        }
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException();
        return new SourceFileMetadata.Observation(Optional.empty());
    }

    private static void checkAttributes(Arena arena, int fd, boolean flags) throws Throwable {
        // Linux exposes ACLs as system.posix_acl_* xattrs. Reject every visible xattr.
        if ((long) calls.list().invokeExact(fd, MemorySegment.NULL, 0L) != 0)
            throw new SourceFileMetadata.Unavailable(
                    "File ACLs or extended attributes cannot be safely preserved");
        if (!flags) return;
        var value = arena.allocate(8, 8);
        if ((int) calls.ioctl().invokeExact(fd, FS_IOC_GETFLAGS, value) != 0
                || (value.get(JAVA_INT, 0) & ~FS_EXTENT_FL) != 0)
            throw new SourceFileMetadata.Unavailable("File flags cannot be safely preserved");
        var fsx = arena.allocate(28, 4);
        if ((int) calls.ioctl().invokeExact(fd, FS_IOC_FSGETXATTR, fsx) != 0
                || fsx.get(JAVA_INT, 0) != 0
                || fsx.get(JAVA_INT, 12) != 0)
            throw new SourceFileMetadata.Unavailable(
                    "File extended flags or project ID cannot be safely preserved");
    }

    private static void withPinned(Path path, Object key, LinuxSourceOperation operation)
            throws IOException {
        withPinned(path, key, OPEN_FLAGS, operation);
    }

    private static void withPinned(
            Path path, Object key, long flags, LinuxSourceOperation operation) throws IOException {
        requireSupported();
        try (var arena = Arena.ofConfined()) {
            var how = arena.allocate(24, 8);
            how.set(JAVA_LONG, 0, flags);
            how.set(JAVA_LONG, 16, RESOLVE_NO_SYMLINKS);
            var state = arena.allocate(Linker.Option.captureStateLayout());
            long result =
                    (long)
                            calls.syscall()
                                    .invokeExact(
                                            state,
                                            SYS_OPENAT2,
                                            AT_FDCWD,
                                            arena.allocateFrom(path.toString()),
                                            how,
                                            24L);
            if (result < 0) {
                int errno = (int) calls.errno().get(state, 0L);
                if (errno == 38 || errno == 22 || errno == 95) throw unavailable();
                throw new IOException(
                        "Cannot pin path without symbolic links (errno " + errno + ")");
            }
            if (result > Integer.MAX_VALUE) throw new IOException("Invalid pinned descriptor");
            int fd = (int) result;
            try {
                if (key != null
                        && !Objects.equals(
                                key, readProcAttributes(fd, "basic:fileKey").get("fileKey")))
                    throw new IOException("Pinned path identity changed");
                operation.run(arena, fd);
            } finally {
                int ignored = (int) calls.close().invokeExact(fd);
            }
        } catch (IOException failure) {
            throw failure;
        } catch (Error failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IOException("Linux source operation unavailable", failure);
        }
    }

    private static Map<String, Object> readProcAttributes(int fd, String attributes)
            throws IOException {
        try {
            return Files.readAttributes(Path.of("/proc/self/fd/" + fd), attributes);
        } catch (NoSuchFileException missingProc) {
            throw unavailable();
        }
    }

    private static UnsupportedOperationException unavailable() {
        return new UnsupportedOperationException(
                "The filesystem does not support safe exclusive source publication");
    }
}
