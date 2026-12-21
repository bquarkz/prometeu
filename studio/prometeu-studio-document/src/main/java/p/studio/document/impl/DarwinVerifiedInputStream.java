package p.studio.document.impl;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/** Reads only from the same Darwin descriptor whose identity, mode and ACL were checked. */
final class DarwinVerifiedInputStream extends InputStream {
    private final Arena arena;
    private final MethodHandle read;
    private final MethodHandle close;
    private final int fd;
    private boolean closed;

    DarwinVerifiedInputStream(Path path, Object expectedKey) throws IOException {
        if (!"Mac OS X".equals(System.getProperty("os.name"))
                || !("aarch64".equals(System.getProperty("os.arch"))
                        || "x86_64".equals(System.getProperty("os.arch"))))
            throw new IOException("Verified native reads unavailable");
        var attributes =
                Files.readAttributes(path, "unix:dev,ino,fileKey", LinkOption.NOFOLLOW_LINKS);
        if (!Objects.equals(expectedKey, attributes.get("fileKey"))
                || !(attributes.get("dev") instanceof Number device)
                || !(attributes.get("ino") instanceof Number inode))
            throw new IOException("Draft identity changed");
        var memory = Arena.ofConfined();
        int opened = -1;
        MethodHandle closeCall = null;
        try {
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
            var uid =
                    linker.downcallHandle(
                            symbols.find("geteuid").orElseThrow(), FunctionDescriptor.of(JAVA_INT));
            var getAcl =
                    linker.downcallHandle(
                            symbols.find("acl_get_fd_np").orElseThrow(),
                            FunctionDescriptor.of(ADDRESS, JAVA_INT, JAVA_INT),
                            Linker.Option.captureCallState("errno"));
            var free =
                    linker.downcallHandle(
                            symbols.find("acl_free").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, ADDRESS));
            closeCall =
                    linker.downcallHandle(
                            symbols.find("close").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT));
            var readCall =
                    linker.downcallHandle(
                            symbols.find("read").orElseThrow(),
                            FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG));
            opened = (int) open.invokeExact(memory.allocateFrom(path.toString()), 0x20000004);
            if (opened < 0) throw new IOException("Cannot open private draft");
            var info = memory.allocate(144, JAVA_LONG.byteAlignment());
            if ((int) stat.invokeExact(opened, info) != 0
                    || info.get(JAVA_INT, 0) != device.intValue()
                    || info.get(JAVA_LONG, 8) != inode.longValue())
                throw new IOException("Draft identity changed");
            int mode = Short.toUnsignedInt(info.get(JAVA_SHORT, 4));
            if ((mode & 0170000) != 0100000
                    || (mode & 0077) != 0
                    || info.get(JAVA_INT, 16) != (int) uid.invokeExact())
                throw new IOException("Draft is not private");
            var callState = memory.allocate(Linker.Option.captureStateLayout());
            var acl = (MemorySegment) getAcl.invokeExact(callState, opened, 0x100);
            if (acl.address() != 0) {
                int ignored = (int) free.invokeExact(acl);
                throw new IOException("Extended ACL on draft");
            }
            var errno =
                    Linker.Option.captureStateLayout()
                            .varHandle(MemoryLayout.PathElement.groupElement("errno"));
            if ((int) errno.get(callState, 0L) != 2)
                throw new IOException("Cannot verify draft ACL");
            this.arena = memory;
            this.fd = opened;
            this.close = closeCall;
            this.read = readCall;
        } catch (Throwable failure) {
            if (opened >= 0 && closeCall != null)
                try {
                    int ignored = (int) closeCall.invokeExact(opened);
                } catch (Throwable ignored) {
                }
            memory.close();
            if (failure instanceof IOException io) throw io;
            throw new IOException("Verified native reads unavailable", failure);
        }
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(one[0]);
    }

    @Override
    public int read(byte[] destination, int offset, int length) throws IOException {
        Objects.checkFromIndexSize(offset, length, destination.length);
        if (closed) throw new IOException("Draft stream closed");
        if (length == 0) return 0;
        try (var temporary = Arena.ofConfined()) {
            int size = Math.min(length, 65536);
            var buffer = temporary.allocate(size);
            long count = (long) read.invokeExact(fd, buffer, (long) size);
            if (count < 0) throw new IOException("Draft read failed");
            if (count == 0) return -1;
            MemorySegment.copy(buffer, 0, MemorySegment.ofArray(destination), offset, count);
            return (int) count;
        } catch (IOException failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IOException("Draft read failed", failure);
        }
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        try {
            if ((int) close.invokeExact(fd) != 0) throw new IOException("Draft close failed");
        } catch (IOException failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IOException("Draft close failed", failure);
        } finally {
            arena.close();
        }
    }
}
