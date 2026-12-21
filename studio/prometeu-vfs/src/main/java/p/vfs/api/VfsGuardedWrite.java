package p.vfs.api;

import java.io.IOException;

/** Publishes exactly the supplied bytes using a caller-provided secure writer. */
@FunctionalInterface
public interface VfsGuardedWrite {
    /** Returns the verified file key of the published file, or null if unavailable. */
    String publish(byte[] bytes) throws IOException;
}
