package p.studio.document.impl;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/** Creates one private directory relative to an identity-checked Darwin descriptor. */
final class DarwinPrivateDirectory {
    private DarwinPrivateDirectory() {}

    static void create(Path parent, String name) throws IOException {
        if (!"Mac OS X".equals(System.getProperty("os.name")))
            throw new IOException("Private directory creation unavailable on this platform");
        var arch = System.getProperty("os.arch");
        if (!"aarch64".equals(arch) && !"x86_64".equals(arch))
            throw new IOException("Unsupported Darwin architecture");
        var attrs = Files.readAttributes(parent, "unix:dev,ino,fileKey", LinkOption.NOFOLLOW_LINKS);
        if (attrs.get("fileKey") == null
                || !(attrs.get("dev") instanceof Number device)
                || !(attrs.get("ino") instanceof Number inode))
            throw new IOException("Private directory identity unavailable");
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
            var mkdir =
                    linker.downcallHandle(
                            symbols.find("mkdirat").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT));
            var sync =
                    linker.downcallHandle(
                            symbols.find("fsync").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT));
            var close =
                    linker.downcallHandle(
                            symbols.find("close").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT));
            int fd = (int) open.invokeExact(arena.allocateFrom(parent.toString()), 0x20100000);
            if (fd < 0) throw new IOException("Cannot pin parent directory");
            try {
                var info = arena.allocate(144, JAVA_LONG.byteAlignment());
                if ((int) stat.invokeExact(fd, info) != 0
                        || info.get(JAVA_INT, 0) != device.intValue()
                        || info.get(JAVA_LONG, 8) != inode.longValue())
                    throw new IOException("Directory identity changed");
                if ((int) mkdir.invokeExact(fd, arena.allocateFrom(name), 0700) != 0)
                    throw new IOException("Cannot create private directory");
                if ((int) sync.invokeExact(fd) != 0)
                    throw new IOException("Cannot synchronize parent directory");
                if (!Objects.equals(
                        attrs.get("fileKey"),
                        Files.readAttributes(parent, "basic:fileKey", LinkOption.NOFOLLOW_LINKS)
                                .get("fileKey")))
                    throw new IOException("Directory identity changed");
            } finally {
                int ignored = (int) close.invokeExact(fd);
            }
        } catch (IOException failure) {
            throw failure;
        } catch (Throwable unavailable) {
            throw new IOException("Private directory creation unavailable", unavailable);
        }
    }
}
