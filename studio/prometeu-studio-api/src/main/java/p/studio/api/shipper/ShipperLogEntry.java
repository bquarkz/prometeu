package p.studio.api.shipper;

import java.time.Instant;
import p.studio.api.execution.StructuredLogEvent;
import java.util.Objects;

public record ShipperLogEntry(
        ShipperLogSource source,
        ShipperLogSeverity severity,
        String message,
        Instant timestamp, StructuredLogEvent event) {
    public ShipperLogEntry {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(event, "event");
        timestamp = timestamp == null ? Instant.now() : timestamp;
        if (message.isEmpty()) {
            throw new IllegalArgumentException("message must not be blank");
        }
    }

    public ShipperLogEntry(ShipperLogSource source, ShipperLogSeverity severity, String message, Instant timestamp) {
        this(source, severity, message, timestamp,
                StructuredLogEvent.text("studio.output", source.name().toLowerCase(java.util.Locale.ROOT), message));
    }

    public static ShipperLogEntry event(ShipperLogSource source, ShipperLogSeverity severity, String name,
                                        String template, java.util.Map<String, p.studio.api.execution.LogValue> fields) {
        var event = StructuredLogEvent.local(name, source.name().toLowerCase(java.util.Locale.ROOT), template, fields);
        return new ShipperLogEntry(source, severity, event.message(), Instant.now(), event);
    }

    public static ShipperLogEntry info(ShipperLogSource source, String message) {
        return new ShipperLogEntry(source, ShipperLogSeverity.INFO, message, Instant.now());
    }

    public static ShipperLogEntry error(ShipperLogSource source, String message) {
        return new ShipperLogEntry(source, ShipperLogSeverity.ERROR, message, Instant.now());
    }
}
