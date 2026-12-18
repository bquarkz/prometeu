package p.studio.api.shipper;

import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import p.studio.api.execution.LogValue;
import p.studio.api.execution.StructuredLogEvent;

public record ShipperLogEntry(
        ShipperLogSource source,
        ShipperLogSeverity severity,
        String message,
        Instant timestamp,
        StructuredLogEvent event) {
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

    public ShipperLogEntry(
            ShipperLogSource source,
            ShipperLogSeverity severity,
            String message,
            Instant timestamp) {
        this(
                source,
                severity,
                message,
                timestamp,
                StructuredLogEvent.text(
                        "studio.output", source.name().toLowerCase(Locale.ROOT), message));
    }

    public static ShipperLogEntry event(
            ShipperLogSource source,
            ShipperLogSeverity severity,
            String name,
            String template,
            Map<String, LogValue> fields) {
        var event =
                StructuredLogEvent.local(
                        name, source.name().toLowerCase(Locale.ROOT), template, fields);
        return new ShipperLogEntry(source, severity, event.message(), Instant.now(), event);
    }

    public static ShipperLogEntry info(ShipperLogSource source, String message) {
        return new ShipperLogEntry(source, ShipperLogSeverity.INFO, message, Instant.now());
    }

    public static ShipperLogEntry error(ShipperLogSource source, String message) {
        return new ShipperLogEntry(source, ShipperLogSeverity.ERROR, message, Instant.now());
    }
}
