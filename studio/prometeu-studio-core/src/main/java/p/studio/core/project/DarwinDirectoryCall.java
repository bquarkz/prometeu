package p.studio.core.project;

import java.lang.foreign.Arena;

@FunctionalInterface
interface DarwinDirectoryCall {
    void run(DarwinSourceCalls calls, Arena memory, int fd) throws Throwable;
}
