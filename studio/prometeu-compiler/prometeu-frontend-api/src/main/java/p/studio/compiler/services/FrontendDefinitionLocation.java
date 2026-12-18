package p.studio.compiler.services;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;

public record FrontendDefinitionLocation(
        Path path, int startOffset, int endOffset, FrontendSourceDocument source) {

    public FrontendDefinitionLocation(Path path, int startOffset, int endOffset) {
        this(path, startOffset, endOffset, null);
    }

    public FrontendDefinitionLocation {
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        if (startOffset < 0) {
            throw new IllegalArgumentException("startOffset must not be negative");
        }
        if (endOffset < startOffset) {
            throw new IllegalArgumentException("endOffset must not be before startOffset");
        }
        if (source != null
                && (!path.equals(source.path())
                        || endOffset > source.text().getBytes(StandardCharsets.UTF_8).length)) {
            throw new IllegalArgumentException("location must fit its source revision");
        }
    }
}
