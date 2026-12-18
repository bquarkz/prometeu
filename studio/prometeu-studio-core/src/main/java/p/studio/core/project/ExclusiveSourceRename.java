package p.studio.core.project;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/** Bridges the exclusive, directory-relative rename absent from SecureDirectoryStream. */
final class ExclusiveSourceRename {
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

    @FunctionalInterface
    interface Guard {
        void verify() throws IOException;
    }

    private ExclusiveSourceRename() {}

    static void requireSupported() {
        final var arch = System.getProperty("os.arch");
        if (!"Mac OS X".equals(System.getProperty("os.name"))
                || !("aarch64".equals(arch) || "x86_64".equals(arch))) throw unavailable();
        if (Native.CALLS == null) throw unavailable();
    }

    static void publish(
            Path parent, Object directoryKey, Path staging, Path destination, Guard guard)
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
            Guard guard)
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
            Native calls,
            Arena memory,
            int sourceFd,
            Path source,
            int destinationFd,
            Path destination,
            Guard guard)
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

    @FunctionalInterface
    private interface DirectoryCall {
        void run(Native calls, Arena memory, int fd) throws Throwable;
    }

    private static void withPinnedPath(Path path, Object key, int flags, DirectoryCall action)
            throws IOException {
        requireSupported();
        final var calls = Native.CALLS;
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

    private record Native(
            MethodHandle open,
            MethodHandle stat,
            MethodHandle rename,
            MethodHandle mkdir,
            MethodHandle close,
            MethodHandle getAcl,
            MethodHandle freeAcl,
            VarHandle errno) {
        static final Native CALLS = load();

        private static Native load() {
            try {
                final var linker = Linker.nativeLinker();
                final var symbols = linker.defaultLookup();
                final var fstat =
                        symbols.find("fstat$INODE64").or(() -> symbols.find("fstat")).orElseThrow();
                final var errno =
                        Linker.Option.captureStateLayout()
                                .varHandle(MemoryLayout.PathElement.groupElement("errno"));
                return new Native(
                        linker.downcallHandle(
                                symbols.find("open").orElseThrow(),
                                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
                                Linker.Option.firstVariadicArg(2)),
                        linker.downcallHandle(
                                fstat, FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS)),
                        linker.downcallHandle(
                                symbols.find("renameatx_np").orElseThrow(),
                                FunctionDescriptor.of(
                                        JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT),
                                Linker.Option.captureCallState("errno")),
                        linker.downcallHandle(
                                symbols.find("mkdirat").orElseThrow(),
                                FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
                                Linker.Option.captureCallState("errno")),
                        linker.downcallHandle(
                                symbols.find("close").orElseThrow(),
                                FunctionDescriptor.of(JAVA_INT, JAVA_INT)),
                        linker.downcallHandle(
                                symbols.find("acl_get_fd_np").orElseThrow(),
                                FunctionDescriptor.of(ADDRESS, JAVA_INT, JAVA_INT),
                                Linker.Option.captureCallState("errno")),
                        linker.downcallHandle(
                                symbols.find("acl_free").orElseThrow(),
                                FunctionDescriptor.of(JAVA_INT, ADDRESS)),
                        errno);
            } catch (RuntimeException | LinkageError unavailable) {
                return null;
            }
        }

        private void closeDirectory(int fd) {
            try {
                final int ignored = (int) close.invokeExact(fd);
            } catch (Throwable ignored) {
                // Closing this read-only descriptor cannot invalidate a completed rename.
            }
        }
    }
}
