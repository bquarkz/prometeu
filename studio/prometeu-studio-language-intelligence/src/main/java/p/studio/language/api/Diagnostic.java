package p.studio.language.api;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public record Diagnostic(
        Optional<DiagnosticLocation> location,
        String severity,
        String code,
        String phase,
        String messageTemplate,
        Map<String, String> parameters,
        String message,
        Path sourcePath,
        String origin,
        String identity,
        List<DiagnosticRelated> related) {
    public Diagnostic {
        Objects.requireNonNull(location);
        Objects.requireNonNull(severity);
        Objects.requireNonNull(code);
        Objects.requireNonNull(phase);
        Objects.requireNonNull(messageTemplate);
        parameters = Map.copyOf(parameters);
        Objects.requireNonNull(message);
        Objects.requireNonNull(sourcePath);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(identity);
        related = List.copyOf(related);
    }
}
