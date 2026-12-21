package p.studio.document.api;

import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;
import p.vfs.api.Vfs;

/** Release is invoked once when an open document closes, e.g. CatalogVfs.release. */
public record DocumentOrigin(
        Vfs vfs, boolean readOnly, DocumentPublisher publisher, Consumer<Path> release) {
    public DocumentOrigin {
        Objects.requireNonNull(vfs);
        Objects.requireNonNull(release);
        if (!readOnly) Objects.requireNonNull(publisher);
    }
}
