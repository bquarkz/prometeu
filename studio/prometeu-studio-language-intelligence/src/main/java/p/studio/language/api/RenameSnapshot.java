package p.studio.language.api;

import java.util.Objects;
import java.util.Optional;

/** Captured source revisions and project inputs for a semantic rename analysis. */
public record RenameSnapshot(
        DeclarationSnapshot declaration, Optional<DiagnosticProjectInputs> projectInputs) {
    public RenameSnapshot {
        Objects.requireNonNull(declaration);
        Objects.requireNonNull(projectInputs);
    }
}
