package p.studio.api.diagnostic;

import java.util.*;
import p.studio.api.values.ValueMaps;

/** Neutral diagnostic defaults; no producer semantics, serialization or IO. */
public final class DiagnosticValues {
    private DiagnosticValues() {}

    public static Map<String, Object> issue(String code, String severity, String message) {
        return ValueMaps.fields(
                "issueId",
                UUID.randomUUID().toString(),
                "producer",
                ValueMaps.fields("component", "unknown", "owner", null, "languageId", null),
                "code",
                code,
                "codeOrigin",
                "studio-adapter",
                "templateId",
                null,
                "templateParameters",
                Map.of(),
                "checkId",
                null,
                "severity",
                severity,
                "phase",
                null,
                "stageId",
                null,
                "failureKind",
                "unknown",
                "message",
                message,
                "facts",
                Map.of(),
                "explanation",
                ValueMaps.fields(
                        "id", null, "summary", null, "rule", null, "availability", "unavailable"),
                "semanticContext",
                ValueMaps.fields("availability", "unavailable", "facts", Map.of()),
                "origin",
                null,
                "related",
                List.of(),
                "suggestedChecks",
                List.of(),
                "limitations",
                List.of());
    }

    public static Map<String, Object> limitation(String code, String message) {
        return ValueMaps.fields("code", code, "message", message);
    }

    public static Map<String, Object> stage(String id, String status) {
        return ValueMaps.fields("stageId", id, "status", status);
    }

    public static Map<String, Object> legacySummary(String scope) {
        return ValueMaps.fields(
                "scope",
                scope,
                "validationStatus",
                "not-evaluated",
                "counts",
                ValueMaps.fields("errors", null, "warnings", null, "infos", null),
                "stages",
                List.of(),
                "coverage",
                ValueMaps.fields(
                        "details",
                        "unavailable",
                        "revisions",
                        "unavailable",
                        "limitations",
                        List.of(
                                limitation(
                                        "LEGACY_DIAGNOSTICS",
                                        "Producer supplied only legacy diagnostics"))));
    }

    public static String evaluate(List<Map<String, Object>> issues) {
        if (issues.stream()
                .anyMatch(issue ->
                        "ERROR".equals(issue.get("severity"))
                                && Set.of(
                                                "internal-failure",
                                                "infrastructure-failure",
                                                "verification-limit")
                                        .contains(
                                                Objects.toString(
                                                        issue.get("failureKind"), "unknown"))))
            return "failed";
        return issues.stream().anyMatch(issue -> "ERROR".equals(issue.get("severity")))
                ? "rejected"
                : "passed";
    }
}
