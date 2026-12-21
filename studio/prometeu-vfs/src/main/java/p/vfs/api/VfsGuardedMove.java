package p.vfs.api;

import java.io.IOException;

/** Publishes a move and returns the verified file key at its destination. */
@FunctionalInterface
public interface VfsGuardedMove {
    String move() throws IOException;
}
