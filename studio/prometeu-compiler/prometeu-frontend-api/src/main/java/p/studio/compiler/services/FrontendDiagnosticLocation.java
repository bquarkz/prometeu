package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.Objects;

/** Half-open UTF-16 offsets; an empty range remains a valid location. */
public record FrontendDiagnosticLocation(Path path, int startOffset, int endOffset) {
    public FrontendDiagnosticLocation {
        Objects.requireNonNull(path);
        if (startOffset < 0 || endOffset < startOffset)
            throw new IllegalArgumentException("invalid range");
    }
}
