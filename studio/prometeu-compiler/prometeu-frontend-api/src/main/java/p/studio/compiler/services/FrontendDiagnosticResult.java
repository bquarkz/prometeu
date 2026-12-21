package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

public record FrontendDiagnosticResult(
        FrontendDiagnosticStatus status,
        List<FrontendDiagnostic> diagnostics,
        List<String> completedPhases,
        List<String> limitations) {
    public FrontendDiagnosticResult(
            FrontendDiagnosticStatus status,
            List<FrontendDiagnostic> diagnostics,
            List<String> completedPhases) {
        this(status, diagnostics, completedPhases, List.of());
    }

    public FrontendDiagnosticResult {
        Objects.requireNonNull(status);
        diagnostics = List.copyOf(diagnostics);
        completedPhases = List.copyOf(completedPhases);
        limitations = List.copyOf(limitations);
    }
}
