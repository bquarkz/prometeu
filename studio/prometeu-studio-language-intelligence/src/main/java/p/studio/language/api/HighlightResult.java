package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record HighlightResult(HighlightSnapshot snapshot, List<HighlightSpan> spans) {
    public HighlightResult {
        Objects.requireNonNull(snapshot);
        spans = List.copyOf(spans);
    }
}
