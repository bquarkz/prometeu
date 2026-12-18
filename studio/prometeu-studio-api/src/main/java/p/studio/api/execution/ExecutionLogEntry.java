package p.studio.api.execution;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

public record ExecutionLogEntry(
        long sequence,
        Instant timestamp,
        ExecutionLogSource source,
        ExecutionLogSeverity severity,
        String message,
        StructuredLogEvent event) {

    public ExecutionLogEntry {
        if (sequence <= 0L) {
            throw new IllegalArgumentException("sequence must be positive");
        }
        timestamp = timestamp == null ? Instant.now() : timestamp;
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(message);
        Objects.requireNonNull(event);
        if (!message.equals(event.message()))
            throw new IllegalArgumentException("Event message mismatch");
    }

    public ExecutionLogEntry(
            long sequence,
            Instant timestamp,
            ExecutionLogSource source,
            ExecutionLogSeverity severity,
            String message) {
        this(
                sequence,
                timestamp,
                source,
                severity,
                message,
                StructuredLogEvent.text(
                        "studio.output", source.name().toLowerCase(Locale.ROOT), message));
    }
}
