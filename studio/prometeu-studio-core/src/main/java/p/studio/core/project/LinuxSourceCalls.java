package p.studio.core.project;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;

record LinuxSourceCalls(
        MethodHandle syscall,
        MethodHandle rename,
        MethodHandle close,
        MethodHandle list,
        MethodHandle ioctl,
        VarHandle errno) {
    static LinuxSourceCalls load() {
        try {
            var linker = Linker.nativeLinker();
            var symbols = linker.defaultLookup();
            return new LinuxSourceCalls(
                    linker.downcallHandle(
                            symbols.find("syscall").orElseThrow(),
                            FunctionDescriptor.of(
                                    JAVA_LONG, JAVA_LONG, JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG),
                            Linker.Option.firstVariadicArg(1),
                            Linker.Option.captureCallState("errno")),
                    linker.downcallHandle(
                            symbols.find("renameat2").orElseThrow(),
                            FunctionDescriptor.of(
                                    JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT),
                            Linker.Option.captureCallState("errno")),
                    linker.downcallHandle(
                            symbols.find("close").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT)),
                    linker.downcallHandle(
                            symbols.find("flistxattr").orElseThrow(),
                            FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG)),
                    linker.downcallHandle(
                            symbols.find("ioctl").orElseThrow(),
                            FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, ADDRESS),
                            Linker.Option.firstVariadicArg(2)),
                    Linker.Option.captureStateLayout()
                            .varHandle(MemoryLayout.PathElement.groupElement("errno")));
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
    }
}
