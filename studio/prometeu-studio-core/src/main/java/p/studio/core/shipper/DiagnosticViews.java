package p.studio.core.shipper;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import p.studio.api.values.ValueMaps;

/** Bounded Studio aggregation of already-produced issues; no language interpretation. */
public final class DiagnosticViews {
    public static final int MAX_ISSUES = 1024, MAX_BYTES = 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();

    private DiagnosticViews() {}

    public record View(List<Map<String, Object>> issues, Map<String, Object> summary) {
        public View {
            issues = issues.stream().map(ValueMaps::object).toList();
            summary = ValueMaps.object(summary);
        }
    }

    public static View view(
            List<Map<String, Object>> input,
            String scope,
            String evaluation,
            List<Map<String, Object>> stages,
            String revisionCoverage) {
        long errors = input.stream().filter(issue -> "ERROR".equals(issue.get("severity"))).count();
        long warnings =
                input.stream().filter(issue -> "WARNING".equals(issue.get("severity"))).count();
        long infos = input.stream().filter(issue -> "INFO".equals(issue.get("severity"))).count();
        var issues = new ArrayList<Map<String, Object>>();
        int bytes = 2;
        for (var issue : input) {
            final int size;
            try {
                size = JSON.writeValueAsBytes(issue).length + (issues.isEmpty() ? 0 : 1);
            } catch (JsonProcessingException failure) {
                throw new IllegalArgumentException("Non-JSON diagnostic", failure);
            }
            if (issues.size() == MAX_ISSUES || bytes + size > MAX_BYTES) break;
            issues.add(issue);
            bytes += size;
        }
        boolean complete = issues.size() == input.size();
        var limitations =
                complete
                        ? List.of()
                        : List.of(
                                ValueMaps.fields(
                                        "code",
                                        "LIMIT_EXCEEDED",
                                        "message",
                                        "Diagnostic details exceed the public payload budget",
                                        "maxIssues",
                                        MAX_ISSUES,
                                        "maxBytes",
                                        MAX_BYTES,
                                        "totalIssues",
                                        input.size()));
        return new View(
                issues,
                ValueMaps.fields(
                        "scope",
                        scope,
                        "validationStatus",
                        evaluation,
                        "counts",
                        ValueMaps.fields("errors", errors, "warnings", warnings, "infos", infos),
                        "stages",
                        stages,
                        "coverage",
                        ValueMaps.fields(
                                "details",
                                complete ? "complete" : "partial",
                                "revisions",
                                revisionCoverage,
                                "limitations",
                                limitations)));
    }
}
