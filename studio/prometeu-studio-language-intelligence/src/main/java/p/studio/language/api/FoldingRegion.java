package p.studio.language.api;

import java.util.Objects;
import java.util.Optional;

/**
 * An end-exclusive range. Identity is scoped to the source and must be unique in the result. An
 * absent identity allows folding without retaining collapse across revisions.
 */
public record FoldingRegion(int startUtf16, int endUtf16, Optional<String> identity) {
    public FoldingRegion {
        if (startUtf16 < 0 || endUtf16 <= startUtf16)
            throw new IllegalArgumentException("Invalid fold range");
        Objects.requireNonNull(identity);
    }
}
