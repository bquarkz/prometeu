package p.packer.dtos;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import p.packer.messages.diagnostics.PackerDiagnosticCategory;
import p.packer.messages.diagnostics.PackerDiagnosticSeverity;

public record PackerDiagnosticDTO(
        PackerDiagnosticSeverity severity,
        PackerDiagnosticCategory category,
        String message,
        Path evidencePath,
        boolean blocking,
        String code,
        Map<String, Object> context) {

    public PackerDiagnosticDTO(
            PackerDiagnosticSeverity severity,
            PackerDiagnosticCategory category,
            String message,
            Path evidencePath,
            boolean blocking) {
        this(severity, category, message, evidencePath, blocking, null, Map.of());
    }

    public PackerDiagnosticDTO {
        context =
                context == null
                        ? Map.of()
                        : Collections.unmodifiableMap(new LinkedHashMap<>(context));
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(category, "category");
        message = Objects.requireNonNull(message, "message").trim();
        evidencePath = evidencePath == null ? null : evidencePath.toAbsolutePath().normalize();
        if (message.isBlank()) {
            throw new IllegalArgumentException("message must not be blank");
        }
    }
}
