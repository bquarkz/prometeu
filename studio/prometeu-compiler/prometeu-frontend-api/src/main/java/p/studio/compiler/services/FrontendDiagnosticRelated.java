package p.studio.compiler.services;

import java.util.Objects;
import java.util.Optional;

public record FrontendDiagnosticRelated(
        String message, String relation, Optional<FrontendDiagnosticLocation> location) {
    public FrontendDiagnosticRelated {
        Objects.requireNonNull(message);
        Objects.requireNonNull(relation);
        Objects.requireNonNull(location);
    }
}
