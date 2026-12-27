package p.studio.core.project;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;

record DarwinSourceCalls(
        MethodHandle open,
        MethodHandle stat,
        MethodHandle read,
        MethodHandle rename,
        MethodHandle mkdir,
        MethodHandle close,
        MethodHandle getAcl,
        MethodHandle freeAcl,
        VarHandle errno) {
    static final DarwinSourceCalls CALLS = load();

    private static DarwinSourceCalls load() {
        try {
            final var linker = Linker.nativeLinker();
            final var symbols = linker.defaultLookup();
            final var fstat =
                    symbols.find("fstat$INODE64").or(() -> symbols.find("fstat")).orElseThrow();
            final var errno =
                    Linker.Option.captureStateLayout()
                            .varHandle(MemoryLayout.PathElement.groupElement("errno"));
            return new DarwinSourceCalls(
                    linker.downcallHandle(
                            symbols.find("open").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
                            Linker.Option.firstVariadicArg(2)),
                    linker.downcallHandle(
                            fstat, FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS)),
                    linker.downcallHandle(
                            symbols.find("read").orElseThrow(),
                            FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG)),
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

    void closeDirectory(int fd) {
        try {
            final int ignored = (int) close.invokeExact(fd);
        } catch (Throwable ignored) {
            // Closing this read-only descriptor cannot invalidate a completed rename.
        }
    }
}
