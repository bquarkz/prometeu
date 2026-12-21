package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import p.studio.compiler.messages.FESurfaceContext;

public record FrontendDiagnosticSnapshot(
        FrontendSourceDocument document,
        List<FrontendSourceDocument> sources,
        String contextIdentity,
        boolean contextComplete,
        Optional<FESurfaceContext> projectSurface) {
    public FrontendDiagnosticSnapshot(
            FrontendSourceDocument document,
            List<FrontendSourceDocument> sources,
            String contextIdentity,
            boolean contextComplete) {
        this(document, sources, contextIdentity, contextComplete, Optional.empty());
    }

    public FrontendDiagnosticSnapshot {
        Objects.requireNonNull(document);
        sources = List.copyOf(sources);
        Objects.requireNonNull(contextIdentity);
        Objects.requireNonNull(projectSurface);
    }
}
