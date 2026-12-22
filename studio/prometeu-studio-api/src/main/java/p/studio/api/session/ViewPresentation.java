package p.studio.api.session;

import java.util.*;

public record ViewPresentation(
        List<StyledSpan> spans,
        List<ViewDiagnostic> diagnostics,
        boolean diagnosticsAvailable,
        List<ViewTheme> themes,
        String defaultThemeId) {
    public ViewPresentation(
            List<StyledSpan> spans,
            List<ViewDiagnostic> diagnostics,
            boolean diagnosticsAvailable) {
        this(spans, diagnostics, diagnosticsAvailable, List.of(), "");
    }

    public ViewPresentation {
        spans = List.copyOf(spans);
        diagnostics = List.copyOf(diagnostics);
        themes = List.copyOf(themes);
        Objects.requireNonNull(defaultThemeId, "defaultThemeId");
    }
}
