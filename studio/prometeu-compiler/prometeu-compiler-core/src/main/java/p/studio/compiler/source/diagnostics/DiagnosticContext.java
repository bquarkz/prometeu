package p.studio.compiler.source.diagnostics;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import p.studio.utilities.json.ImmutableJson;

/** Small shared diagnostic value, independent of Studio and transport DTOs. */
public record DiagnosticContext(
        String stageId,
        VerificationContext verification,
        SourceAttribution attribution,
        FailureKind failureKind,
        Map<String, Object> parameters,
        Map<String, Object> enrichment) {
    public DiagnosticContext(
            String stageId,
            VerificationContext verification,
            SourceAttribution attribution,
            FailureKind failureKind,
            Map<String, Object> parameters) {
        this(stageId, verification, attribution, failureKind, parameters, Map.of());
    }

    public DiagnosticContext {
        attribution = attribution == null ? SourceAttribution.unknown("unknown") : attribution;
        failureKind = failureKind == null ? FailureKind.UNKNOWN : failureKind;
        parameters = freeze(parameters == null ? Map.of() : parameters);
        enrichment = ImmutableJson.object(enrichment);
    }

    public static DiagnosticContext unknown() {
        return new DiagnosticContext(null, null, null, FailureKind.UNKNOWN, Map.of());
    }

    public DiagnosticContext withStage(String stage) {
        return new DiagnosticContext(
                stage, verification, attribution, failureKind, parameters, enrichment);
    }

    public DiagnosticContext withFailureKind(FailureKind kind) {
        return new DiagnosticContext(
                stageId, verification, attribution, kind, parameters, enrichment);
    }

    public DiagnosticContext withAttribution(SourceAttribution origin) {
        return new DiagnosticContext(
                stageId, verification, origin, failureKind, parameters, enrichment);
    }

    public DiagnosticContext withEnrichment(Map<String, Object> details) {
        return new DiagnosticContext(
                stageId, verification, attribution, failureKind, parameters, details);
    }

    public DiagnosticContext withParameters(Map<String, Object> facts) {
        return new DiagnosticContext(
                stageId, verification, attribution, failureKind, facts, enrichment);
    }

    private static Map<String, Object> freeze(Map<String, ?> input) {
        var output = new LinkedHashMap<String, Object>();
        input.forEach((key, value) -> output.put(key, freezeValue(value)));
        return Map.copyOf(output);
    }

    private static Object freezeValue(Object value) {
        if (value instanceof String
                || value instanceof Boolean
                || value instanceof Byte
                || value instanceof Short
                || value instanceof Integer
                || value instanceof Long
                || value instanceof Float
                || value instanceof Double
                || value instanceof BigInteger
                || value instanceof BigDecimal) return value;
        if (value instanceof List<?> values)
            return values.stream().map(DiagnosticContext::freezeValue).toList();
        if (value instanceof Map<?, ?> values) {
            var output = new LinkedHashMap<String, Object>();
            values.forEach((key, item) -> output.put((String) key, freezeValue(item)));
            return Map.copyOf(output);
        }
        throw new IllegalArgumentException(
                "diagnostic parameters must be structured scalar/list/map values");
    }
}
