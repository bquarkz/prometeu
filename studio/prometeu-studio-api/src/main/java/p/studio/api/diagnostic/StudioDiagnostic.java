package p.studio.api.diagnostic;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import p.studio.api.values.ValueMaps;

public record StudioDiagnostic(
        String code, DiagnosticSeverity severity, String message, Map<String, Object> details) {
    public StudioDiagnostic(String code, DiagnosticSeverity severity, String message) {
        this(code, severity, message, Map.of());
    }

    public StudioDiagnostic {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(message, "message");
        if (code.isBlank()) {
            throw new IllegalArgumentException("code must not be blank");
        }
        var complete = new LinkedHashMap<>(DiagnosticValues.issue(code, severity.name(), message));
        if (details != null) complete.putAll(details);
        if (!(complete.get("issueId") instanceof String identity) || identity.isBlank())
            complete.put("issueId", UUID.randomUUID().toString());
        details = ValueMaps.object(complete);
    }

    public static StudioDiagnostic fromMap(Map<String, Object> value) {
        return new StudioDiagnostic(
                (String) value.get("code"),
                DiagnosticSeverity.valueOf((String) value.get("severity")),
                (String) value.get("message"),
                value);
    }

    public Map<String, Object> toMap() {
        var value = new LinkedHashMap<>(details);
        value.put("code", code);
        value.put("severity", severity.name());
        value.put("message", message);
        return ValueMaps.object(value);
    }
}
