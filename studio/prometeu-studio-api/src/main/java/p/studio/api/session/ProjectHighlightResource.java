package p.studio.api.session;

import java.util.List;
import java.util.Objects;
import p.studio.api.project.SourceRevision;

/** A catalogue-admitted installed resource captured with its observed VFS identity. */
public record ProjectHighlightResource(
        String sourceId,
        String moduleProject,
        List<String> modulePath,
        String name,
        String text,
        SourceRevision revision) {
    public ProjectHighlightResource {
        Objects.requireNonNull(sourceId);
        Objects.requireNonNull(moduleProject);
        modulePath = List.copyOf(modulePath);
        Objects.requireNonNull(name);
        Objects.requireNonNull(text);
        Objects.requireNonNull(revision);
    }
}
