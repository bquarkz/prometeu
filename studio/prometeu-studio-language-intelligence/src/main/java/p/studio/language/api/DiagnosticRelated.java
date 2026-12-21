package p.studio.language.api;

import java.util.Objects;
import java.util.Optional;

public record DiagnosticRelated(
        String message, String relation, Optional<DiagnosticLocation> location) {
    public DiagnosticRelated {
        Objects.requireNonNull(message);
        Objects.requireNonNull(relation);
        Objects.requireNonNull(location);
    }
}
