package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.Objects;

public record FrontendRenameEdit(
        Path path,
        int startOffset,
        int endOffset,
        String newText) {

    public FrontendRenameEdit {
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        if (startOffset < 0) {
            throw new IllegalArgumentException("startOffset must not be negative");
        }
        if (endOffset < startOffset) {
            throw new IllegalArgumentException("endOffset must not be before startOffset");
        }
        newText = Objects.requireNonNull(newText, "newText");
    }
}
