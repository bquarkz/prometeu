package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.Objects;

/** Immutable text and source identity for one captured document revision. */
public record FrontendStructureDocument(
        Path path, String text, String origin, boolean moduleSurface) {
    public FrontendStructureDocument {
        path = Objects.requireNonNull(path).normalize();
        Objects.requireNonNull(text);
        Objects.requireNonNull(origin);
    }
}
