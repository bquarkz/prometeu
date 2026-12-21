package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

/** Immutable inputs used for one analysis, including its dependency identities. */
public record FrontendHighlightSnapshot(
        FrontendSourceDocument document,
        List<FrontendSourceDocument> sources,
        String contextIdentity) {
    public FrontendHighlightSnapshot {
        Objects.requireNonNull(document);
        sources = List.copyOf(sources);
        Objects.requireNonNull(contextIdentity);
    }
}
