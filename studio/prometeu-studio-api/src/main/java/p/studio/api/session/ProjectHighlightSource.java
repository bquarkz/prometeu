package p.studio.api.session;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Immutable text and module coordinates consumed by structural highlighting. */
public record ProjectHighlightSource(
        Path path,
        String text,
        String origin,
        String name,
        String languageId,
        boolean readOnly,
        String moduleProject,
        List<String> modulePath,
        ProjectHighlightSourceRole role) {
    public ProjectHighlightSource {
        path = Objects.requireNonNull(path).toAbsolutePath().normalize();
        Objects.requireNonNull(text);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(name);
        Objects.requireNonNull(languageId);
        modulePath = List.copyOf(modulePath);
        Objects.requireNonNull(role);
    }
}
