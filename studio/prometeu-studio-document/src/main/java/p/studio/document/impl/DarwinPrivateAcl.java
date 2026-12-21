package p.studio.document.impl;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/** Darwin ACL check on a descriptor whose device and inode match the expected file. */
final class DarwinPrivateAcl {
    private DarwinPrivateAcl() {}

    static void requireNone(Path path, Object expectedKey, boolean directory) throws IOException {
        if (!"Mac OS X".equals(System.getProperty("os.name")))
            throw new IOException("Darwin ACL verification unavailable");
        var arch = System.getProperty("os.arch");
        if (!"aarch64".equals(arch) && !"x86_64".equals(arch))
            throw new IOException("Unsupported Darwin architecture");
        var attributes =
                Files.readAttributes(path, "unix:dev,ino,fileKey", LinkOption.NOFOLLOW_LINKS);
        if (!Objects.equals(expectedKey, attributes.get("fileKey"))
                || !(attributes.get("dev") instanceof Number device)
                || !(attributes.get("ino") instanceof Number inode))
            throw new IOException("Private storage identity changed");
        try (var arena = Arena.ofConfined()) {
            var linker = Linker.nativeLinker();
            var symbols = linker.defaultLookup();
            var open =
                    linker.downcallHandle(
                            symbols.find("open").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
                            Linker.Option.firstVariadicArg(2));
            var stat =
                    linker.downcallHandle(
                            symbols.find("fstat$INODE64")
                                    .or(() -> symbols.find("fstat"))
                                    .orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS));
            var effectiveUser =
                    linker.downcallHandle(
                            symbols.find("geteuid").orElseThrow(), FunctionDescriptor.of(JAVA_INT));
            var close =
                    linker.downcallHandle(
                            symbols.find("close").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT));
            var getAcl =
                    linker.downcallHandle(
                            symbols.find("acl_get_fd_np").orElseThrow(),
                            FunctionDescriptor.of(ADDRESS, JAVA_INT, JAVA_INT),
                            Linker.Option.captureCallState("errno"));
            var free =
                    linker.downcallHandle(
                            symbols.find("acl_free").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, ADDRESS));
            int flags = 0x20000000 | (directory ? 0x00100000 : 0x00000004);
            int fd = (int) open.invokeExact(arena.allocateFrom(path.toString()), flags);
            if (fd < 0) throw new IOException("Cannot pin private storage");
            try {
                var info = arena.allocate(144, JAVA_LONG.byteAlignment());
                if ((int) stat.invokeExact(fd, info) != 0
                        || info.get(JAVA_INT, 0) != device.intValue()
                        || info.get(JAVA_LONG, 8) != inode.longValue())
                    throw new IOException("Private storage identity changed");
                if (info.get(JAVA_INT, 16) != (int) effectiveUser.invokeExact())
                    throw new IOException("Private storage is not owned by the current user");
                int mode = Short.toUnsignedInt(info.get(JAVA_SHORT, 4));
                if ((mode & 0077) != 0 || (mode & 0170000) != (directory ? 0040000 : 0100000))
                    throw new IOException("Private storage permissions are invalid");
                var state = arena.allocate(Linker.Option.captureStateLayout());
                var acl = (MemorySegment) getAcl.invokeExact(state, fd, 0x100);
                if (acl.address() != 0) {
                    int ignored = (int) free.invokeExact(acl);
                    throw new IOException("Extended ACL on private storage");
                }
                var errno =
                        Linker.Option.captureStateLayout()
                                .varHandle(MemoryLayout.PathElement.groupElement("errno"));
                if ((int) errno.get(state, 0L) != 2)
                    throw new IOException("Cannot verify private storage ACL");
            } finally {
                int ignored = (int) close.invokeExact(fd);
            }
        } catch (IOException failure) {
            throw failure;
        } catch (Throwable unavailable) {
            throw new IOException("Darwin ACL verification unavailable", unavailable);
        }
    }
}
