package p.studio.language.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

public record DiagnosticSnapshot(
        HighlightSource document,
        List<HighlightSource> sources,
        String contextIdentity,
        boolean contextComplete,
        Optional<DiagnosticProjectInputs> projectInputs) {
    public DiagnosticSnapshot(
            HighlightSource document,
            List<HighlightSource> sources,
            String contextIdentity,
            boolean contextComplete) {
        this(document, sources, contextIdentity, contextComplete, Optional.empty());
    }

    public DiagnosticSnapshot {
        Objects.requireNonNull(document);
        sources = List.copyOf(sources);
        Objects.requireNonNull(projectInputs);
        Objects.requireNonNull(contextIdentity);
    }
}
