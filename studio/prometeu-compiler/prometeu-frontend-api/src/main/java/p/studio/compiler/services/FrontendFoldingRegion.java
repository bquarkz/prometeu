package p.studio.compiler.services;

import java.util.Objects;
import java.util.Optional;

/**
 * An end-exclusive range. Identity is scoped to the source and must be unique in the result. An
 * absent identity allows folding without retaining collapse across revisions.
 */
public record FrontendFoldingRegion(int startOffset, int endOffset, Optional<String> identity) {
    public FrontendFoldingRegion {
        if (startOffset < 0 || endOffset <= startOffset)
            throw new IllegalArgumentException("Invalid fold range");
        Objects.requireNonNull(identity);
    }
}
