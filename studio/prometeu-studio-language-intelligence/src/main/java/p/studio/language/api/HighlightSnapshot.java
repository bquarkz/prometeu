package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record HighlightSnapshot(
        HighlightSource document, List<HighlightSource> sources, String contextIdentity) {
    public HighlightSnapshot {
        Objects.requireNonNull(document);
        sources = List.copyOf(sources);
        Objects.requireNonNull(contextIdentity);
    }
}
