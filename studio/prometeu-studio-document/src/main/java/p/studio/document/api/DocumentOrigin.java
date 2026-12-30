package p.studio.document.api;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import p.vfs.api.Vfs;

/** Release is invoked once when an open document closes, e.g. CatalogVfs.release. */
public record DocumentOrigin(
        Vfs vfs,
        boolean readOnly,
        DocumentPublisher publisher,
        Consumer<Path> release,
        ToLongFunction<Path> textByteLimit) {
    public static final long DEFAULT_TEXT_BYTE_LIMIT = 4L * 1024 * 1024;

    public DocumentOrigin(
            Vfs vfs, boolean readOnly, DocumentPublisher publisher, Consumer<Path> release) {
        this(vfs, readOnly, publisher, release, ignored -> DEFAULT_TEXT_BYTE_LIMIT);
    }

    public DocumentOrigin {
        Objects.requireNonNull(vfs);
        Objects.requireNonNull(release);
        Objects.requireNonNull(textByteLimit);
        if (!readOnly) Objects.requireNonNull(publisher);
    }

    public long limitFor(Path path) {
        long limit = textByteLimit.applyAsLong(path);
        if (limit < 0 || limit > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid document size limit");
        return limit;
    }
}
