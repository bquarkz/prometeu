package p.studio.api.session;

import java.nio.file.Path;
import java.util.Objects;
import p.studio.api.project.SourceRevision;

/** A published index admitted by the dependency graph and captured from its VFS. */
public record ProjectHighlightDependencyIndex(Path root, String text, SourceRevision revision) {
    public ProjectHighlightDependencyIndex {
        root = Objects.requireNonNull(root).toAbsolutePath().normalize();
        Objects.requireNonNull(text);
        Objects.requireNonNull(revision);
    }
}
