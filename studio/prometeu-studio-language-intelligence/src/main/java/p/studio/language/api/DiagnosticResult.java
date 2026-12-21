package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record DiagnosticResult(
        DiagnosticStatus status,
        List<Diagnostic> diagnostics,
        List<String> completedPhases,
        List<String> limitations) {
    public DiagnosticResult(
            DiagnosticStatus status, List<Diagnostic> diagnostics, List<String> completedPhases) {
        this(status, diagnostics, completedPhases, List.of());
    }

    public DiagnosticResult {
        Objects.requireNonNull(status);
        diagnostics = List.copyOf(diagnostics);
        completedPhases = List.copyOf(completedPhases);
        limitations = List.copyOf(limitations);
    }
}
