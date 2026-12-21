package p.studio.language.api;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

public record HighlightSource(
        Path path,
        String text,
        String origin,
        String name,
        String languageId,
        boolean readOnly,
        String moduleProject,
        List<String> modulePath,
        HighlightSourceRole role) {
    public HighlightSource(
            Path path,
            String text,
            String origin,
            String name,
            String languageId,
            boolean readOnly) {
        this(
                path,
                text,
                origin,
                name,
                languageId,
                readOnly,
                null,
                List.of(),
                HighlightSourceRole.UNKNOWN);
    }

    public HighlightSource {
        path = Objects.requireNonNull(path).toAbsolutePath().normalize();
        Objects.requireNonNull(text);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(name);
        Objects.requireNonNull(languageId);
        modulePath = List.copyOf(modulePath);
        Objects.requireNonNull(role);
        if (moduleProject == null && !modulePath.isEmpty())
            throw new IllegalArgumentException("module path requires a project");
    }
}
