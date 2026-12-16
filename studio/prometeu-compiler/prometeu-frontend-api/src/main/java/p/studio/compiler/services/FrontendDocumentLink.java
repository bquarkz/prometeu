package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.Objects;

public record FrontendDocumentLink(
        Path path,
        int startOffset,
        int endOffset) {

    public FrontendDocumentLink {
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        if (startOffset < 0) {
            throw new IllegalArgumentException("startOffset must not be negative");
        }
        if (endOffset < startOffset) {
            throw new IllegalArgumentException("endOffset must not be before startOffset");
        }
    }
}
