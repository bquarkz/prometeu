package p.studio.api.execution;

import java.util.Map;
import java.util.Set;

public record ExecutionLogQuery(
        long afterSequence,
        int limit,
        Set<ExecutionLogSeverity> severities,
        Set<String> sources,
        String text,
        Map<String, LogValue> properties,
        String name) {
    public ExecutionLogQuery {
        if (afterSequence < 0 || limit < 1 || limit > 2048)
            throw new IllegalArgumentException("Invalid console cursor or limit");
        severities = Set.copyOf(severities);
        sources = Set.copyOf(sources);
        properties = Map.copyOf(properties);
        text = text == null ? "" : text;
        name = name == null ? "" : name;
    }

    public ExecutionLogQuery(
            long afterSequence,
            int limit,
            Set<ExecutionLogSeverity> severities,
            Set<String> sources,
            String text,
            Map<String, LogValue> properties) {
        this(afterSequence, limit, severities, sources, text, properties, "");
    }

    public static ExecutionLogQuery all() {
        return new ExecutionLogQuery(0, 2048, Set.of(), Set.of(), "", Map.of(), "");
    }

    public boolean matches(ExecutionLogEntry entry) {
        var event = entry.event();
        String source =
                event.nativeContext() == null
                        ? entry.source().name()
                        : event.nativeContext().source();
        return matches(entry.severity(), source, event);
    }

    /**
     * Semantic predicates shared with native page projections. The emitting adapter owns cursor
     * semantics.
     */
    public boolean matches(ExecutionLogSeverity severity, String source, StructuredLogEvent event) {
        return (severities.isEmpty() || severities.contains(severity))
                && (sources.isEmpty() || sources.stream().anyMatch(source::equalsIgnoreCase))
                && (name.isEmpty() || name.equals(event.name()))
                && (text.isEmpty() || event.message().contains(text))
                && properties.entrySet().stream()
                        .allMatch(expected ->
                                equalValue(
                                        expected.getValue(),
                                        event.properties().get(expected.getKey())));
    }

    private static boolean equalValue(LogValue expected, LogValue observed) {
        if (observed != null
                && expected.type().equals("float64")
                && observed.type().equals("float64")) {
            return ((Double) expected.value()).doubleValue()
                    == ((Double) observed.value()).doubleValue();
        }
        return expected.equals(observed);
    }
}
