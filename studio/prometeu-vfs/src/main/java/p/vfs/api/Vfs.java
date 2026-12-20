package p.vfs.api;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * A byte-oriented tree. Paths are relative to the opened root; symbolic links are not followed
 * intentionally. Filesystem races are not a security boundary.
 */
public interface Vfs extends AutoCloseable {
    VfsSnapshot snapshot();

    /** Atomically captures a baseline and registers a listener for subsequent publications. */
    VfsObservation observe(Consumer<VfsEvent> listener);

    byte[] read(Path path) throws IOException;

    void invalidate(Path path);

    VfsSnapshot refresh() throws IOException;

    VfsResult write(Path path, long expectedRevision, byte[] bytes) throws IOException;

    VfsResult create(Path path, byte[] bytes) throws IOException;

    VfsResult createDirectory(Path path) throws IOException;

    VfsResult move(Path source, Path destination, long expectedRevision) throws IOException;

    VfsResult delete(Path path, long expectedRevision) throws IOException;

    @Override
    void close();
}
