package p.studio.document.impl;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/** Linux openat2 and descriptor-based private storage operations. */
final class LinuxPrivateStorage {
    private LinuxPrivateStorage() {}

    static void verify(Path path, Object expectedKey, boolean directory) throws IOException {
        perform(path, expectedKey, directory, null, false);
    }

    static InputStream read(Path path, Object expectedKey) throws IOException {
        return perform(path, expectedKey, false, null, true);
    }

    static void create(Path parent, String name) throws IOException {
        var attrs = Files.readAttributes(parent, "basic:fileKey", LinkOption.NOFOLLOW_LINKS);
        perform(parent, attrs.get("fileKey"), true, name, false);
    }

    private static InputStream perform(
            Path path, Object expectedKey, boolean directory, String child, boolean read)
            throws IOException {
        if (!"Linux".equals(System.getProperty("os.name")))
            throw new IOException("Linux private storage unavailable");
        var arch = System.getProperty("os.arch");
        if (!"amd64".equals(arch) && !"x86_64".equals(arch) && !"aarch64".equals(arch))
            throw new IOException("Unsupported Linux architecture");
        try (var arena = Arena.ofConfined()) {
            var linker = Linker.nativeLinker();
            var symbols = linker.defaultLookup();
            var syscall =
                    linker.downcallHandle(
                            symbols.find("syscall").orElseThrow(),
                            FunctionDescriptor.of(
                                    JAVA_LONG, JAVA_LONG, JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG),
                            Linker.Option.firstVariadicArg(1));
            var close =
                    linker.downcallHandle(
                            symbols.find("close").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT));
            var list =
                    linker.downcallHandle(
                            symbols.find("flistxattr").orElseThrow(),
                            FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG));
            var uid =
                    linker.downcallHandle(
                            symbols.find("geteuid").orElseThrow(), FunctionDescriptor.of(JAVA_INT));
            var how = arena.allocate(24, 8);
            how.set(JAVA_LONG, 0, 0x80000L | 0x800L);
            how.set(JAVA_LONG, 16, 0x04L);
            long result =
                    (long)
                            syscall.invokeExact(
                                    437L, -100, arena.allocateFrom(path.toString()), how, 24L);
            if (result < 0 || result > Integer.MAX_VALUE)
                throw new IOException("Cannot pin Linux private storage");
            int fd = (int) result;
            try {
                var proc = Path.of("/proc/self/fd/" + fd);
                if (!"proc".equals(Files.getFileStore(proc.getParent()).type()))
                    throw new IOException("Verified procfs unavailable");
                var attrs = Files.readAttributes(proc, "unix:fileKey,mode,uid");
                if (expectedKey == null
                        || !Objects.equals(expectedKey, attrs.get("fileKey"))
                        || !(attrs.get("mode") instanceof Number mode)
                        || !(attrs.get("uid") instanceof Number owner)
                        || (mode.intValue() & 0077) != 0
                        || (mode.intValue() & 0170000) != (directory ? 0040000 : 0100000)
                        || owner.intValue() != (int) uid.invokeExact())
                    throw new IOException("Linux storage is not private or changed identity");
                if ((long) list.invokeExact(fd, MemorySegment.NULL, 0L) != 0)
                    throw new IOException(
                            "Linux storage has ACLs or attributes, or cannot verify them");
                if (child != null) {
                    var mkdir =
                            linker.downcallHandle(
                                    symbols.find("mkdirat").orElseThrow(),
                                    FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT));
                    var sync =
                            linker.downcallHandle(
                                    symbols.find("fsync").orElseThrow(),
                                    FunctionDescriptor.of(JAVA_INT, JAVA_INT));
                    if ((int) mkdir.invokeExact(fd, arena.allocateFrom(child), 0700) != 0
                            || (int) sync.invokeExact(fd) != 0)
                        throw new IOException(
                                "Cannot create or synchronize Linux private directory");
                }
                return read ? Files.newInputStream(proc) : null;
            } finally {
                int ignored = (int) close.invokeExact(fd);
            }
        } catch (IOException failure) {
            throw failure;
        } catch (Throwable unavailable) {
            throw new IOException("Linux private storage unavailable", unavailable);
        }
    }
}
