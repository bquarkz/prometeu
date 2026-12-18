package p.studio.ui.javafx.play;

import java.math.BigInteger;
import java.util.Objects;
import java.util.function.LongFunction;
import p.studio.api.execution.*;

/** Pure projection helpers; original records remain in the shared store. */
final class LogConsoleProjection {
    static final class RefreshCadence {
        private static final long SLOT_NANOS = 50_000_000L;
        private long nextSlot;

        RefreshCadence(long initialSlot) {
            nextSlot = initialSlot;
        }

        boolean shouldRefresh(long now, boolean filtersChanged) {
            long elapsed = now - nextSlot;
            if (elapsed < 0) return filtersChanged;
            // Keep the original phase while skipping every missed slot after a stall.
            nextSlot = now + (SLOT_NANOS - elapsed % SLOT_NANOS);
            return true;
        }
    }

    static LogValue parseValue(String type, String value) {
        return new LogValue(
                type,
                switch (type) {
                    case "int32" -> Integer.valueOf(value);
                    case "int64", "uint64" -> new BigInteger(value);
                    case "float64" -> Double.valueOf(value);
                    case "boolean" -> {
                        if (!value.equals("true") && !value.equals("false"))
                            throw new IllegalArgumentException("boolean");
                        yield Boolean.valueOf(value);
                    }
                    case "null" -> null;
                    default -> value;
                });
    }

    static String source(ExecutionLogEntry entry) {
        var nativeContext = entry.event().nativeContext();
        return nativeContext == null
                ? entry.source().name()
                : nativeContext.source()
                        + (nativeContext.appId() == null ? "" : "/" + nativeContext.appId());
    }

    static String describe(Row row) {
        var entry = row.entry();
        var event = entry.event();
        var text = new StringBuilder();
        text.append(entry.timestamp())
                .append("  ")
                .append(entry.severity())
                .append("  ")
                .append(source(entry))
                .append("  ")
                .append(event.name())
                .append('\n');
        text.append(entry.message())
                .append("\n\ntemplate: ")
                .append(event.template())
                .append("\ncategory: ")
                .append(event.category())
                .append("\ntag: ")
                .append(event.tag());
        for (var property : event.properties().entrySet())
            text.append('\n')
                    .append(property.getKey())
                    .append(" (")
                    .append(property.getValue().type())
                    .append("): ")
                    .append(property.getValue().render());
        for (var item : event.context().entrySet())
            text.append("\n").append(item.getKey()).append(": ").append(item.getValue());
        if (event.nativeContext() != null) text.append("\nnative: ").append(event.nativeContext());
        if (row.count() > 1)
            text.append("\nrepetitions: ")
                    .append(row.count())
                    .append(" [")
                    .append(entry.sequence())
                    .append("..")
                    .append(row.lastSequence())
                    .append(']');
        return text.toString();
    }

    record Row(ExecutionLogEntry entry, long lastSequence, int count) {
        Row retainedFrom(long oldest, LongFunction<ExecutionLogEntry> original) {
            // Runs contain consecutive original sequences, including across page boundaries.
            return new Row(
                    original.apply(oldest),
                    lastSequence,
                    Math.toIntExact(lastSequence - oldest + 1));
        }

        boolean canAppend(ExecutionLogEntry next) {
            var a = entry.event();
            var b = next.event();
            return lastSequence + 1 == next.sequence()
                    && entry.source() == next.source()
                    && entry.severity() == next.severity()
                    && a.name().equals(b.name())
                    && a.category().equals(b.category())
                    && a.template().equals(b.template())
                    && a.properties().equals(b.properties())
                    && Objects.equals(a.tag(), b.tag())
                    && entry.message().equals(next.message())
                    && a.context().equals(b.context())
                    && sameProducer(a.nativeContext(), b.nativeContext(), count);
        }

        private static boolean sameProducer(NativeLogContext a, NativeLogContext b, int count) {
            if (a == null || b == null) return a == b;
            return a.sessionId().equals(b.sessionId())
                    && a.logEpoch().equals(b.logEpoch())
                    && a.source().equals(b.source())
                    && Objects.equals(a.appId(), b.appId())
                    && a.sequence().add(BigInteger.valueOf(count)).equals(b.sequence());
        }
    }
}
