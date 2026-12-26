package p.studio.language.api;

import java.nio.file.Path;
import java.util.Objects;

/** Immutable text and source identity for one captured document revision. */
public record StructureDocument(Path path, String text, String origin, boolean moduleSurface) {
    public StructureDocument {
        path = Objects.requireNonNull(path).normalize();
        Objects.requireNonNull(text);
        Objects.requireNonNull(origin);
    }
}
