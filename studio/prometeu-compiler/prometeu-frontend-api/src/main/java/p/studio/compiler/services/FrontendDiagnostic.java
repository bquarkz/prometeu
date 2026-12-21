package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public record FrontendDiagnostic(
        Optional<FrontendDiagnosticLocation> location,
        String severity,
        String code,
        String phase,
        String messageTemplate,
        Map<String, String> parameters,
        String message,
        Path sourcePath,
        String origin,
        String identity,
        List<FrontendDiagnosticRelated> related) {
    public FrontendDiagnostic {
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
