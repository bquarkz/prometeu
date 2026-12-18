package p.studio.api.runtime;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.studio.api.execution.*;

public record RuntimeLogEntry(
        ExecutionLogSeverity severity,
        String message,
        Instant timestamp,
        StructuredLogEvent event,
        LogHealth health,
        List<RuntimeLogEntry> entries) {
    public RuntimeLogEntry {
        Objects.requireNonNull(severity);
        entries = List.copyOf(entries);
        Objects.requireNonNull(message);
        timestamp = timestamp == null ? Instant.now() : timestamp;
        if (event == null && health == null)
            throw new IllegalArgumentException("Expected event or log health");
    }

    public RuntimeLogEntry(
            ExecutionLogSeverity severity,
            String message,
            Instant timestamp,
            StructuredLogEvent event,
            LogHealth health) {
        this(severity, message, timestamp, event, health, List.of());
    }

    public static RuntimeLogEntry batch(List<RuntimeLogEntry> entries, LogHealth health) {
        return new RuntimeLogEntry(
                ExecutionLogSeverity.INFO, "", Instant.now(), null, health, entries);
    }

    public RuntimeLogEntry(ExecutionLogSeverity severity, String message, Instant timestamp) {
        this(
                severity,
                message,
                timestamp,
                StructuredLogEvent.text("runtime.output", "runtime", message),
                null);
    }

    public static RuntimeLogEntry health(LogHealth health) {
        return new RuntimeLogEntry(ExecutionLogSeverity.INFO, "", Instant.now(), null, health);
    }

    public static RuntimeLogEntry named(
            ExecutionLogSeverity severity,
            String name,
            String template,
            Map<String, LogValue> properties) {
        var event = StructuredLogEvent.local(name, "runtime", template, properties);
        return new RuntimeLogEntry(severity, event.message(), Instant.now(), event, null);
    }

    public static RuntimeLogEntry info(String message) {
        return new RuntimeLogEntry(ExecutionLogSeverity.INFO, message, Instant.now());
    }

    public static RuntimeLogEntry error(String message) {
        return new RuntimeLogEntry(ExecutionLogSeverity.ERROR, message, Instant.now());
    }
}
