package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

public record FrontendHighlightResult(
        FrontendHighlightSnapshot snapshot, List<FrontendHighlightSpan> spans) {
    public FrontendHighlightResult {
        Objects.requireNonNull(snapshot);
        spans = List.copyOf(spans);
        for (var span : spans)
            if (span.endUtf16() > snapshot.document().text().length())
                throw new IllegalArgumentException("Highlight outside document");
    }
}
