package p.studio.document.api;

import java.nio.file.Path;
import java.util.Objects;

public record DocumentKey(String origin, Path path) {
    public DocumentKey {
        Objects.requireNonNull(origin);
        Objects.requireNonNull(path);
        if (origin.isBlank()
                || path.isAbsolute()
                || !path.normalize().equals(path)
                || path.startsWith(".."))
            throw new IllegalArgumentException("Invalid document key");
    }
}
