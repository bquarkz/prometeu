package p.studio.core.project;

import java.lang.foreign.Arena;

@FunctionalInterface
interface LinuxSourceOperation {
    void run(Arena arena, int fd) throws Throwable;
}
