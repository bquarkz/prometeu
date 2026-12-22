package p.studio.api.session;

import java.util.*;

public record ViewDiagnostic(
        Position start,
        Position end,
        Severity severity,
        String code,
        String message,
        String language,
        String template,
        Map<String, String> parameters) {
    public ViewDiagnostic(
            Position start, Position end, Severity severity, String code, String message) {
        this(start, end, severity, code, message, "", "", Map.of());
    }

    public ViewDiagnostic {
        language = language == null ? "" : language;
        template = template == null ? "" : template;
        parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
    }
}
