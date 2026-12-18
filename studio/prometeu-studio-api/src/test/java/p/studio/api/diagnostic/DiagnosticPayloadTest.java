package p.studio.api.diagnostic;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import p.studio.api.values.ValueMaps;

class DiagnosticPayloadTest {
    @Test
    void issueIdentityAndKnownNullSurviveImmutableNeutralRoundTrip() {
        var input = new LinkedHashMap<>(DiagnosticValues.issue("ORIGINAL", "WARNING", "observed"));
        var facts = new LinkedHashMap<String, Object>();
        facts.put(
                "expectedType",
                ValueMaps.fields("value", null, "availability", "available", "reason", null));
        input.put("semanticContext", ValueMaps.fields("availability", "partial", "facts", facts));
        var issue = StudioDiagnostic.fromMap(input);
        input.clear();
        facts.clear();
        assertEquals(issue.toMap(), StudioDiagnostic.fromMap(issue.toMap()).toMap());
        assertEquals(issue.toMap().get("issueId"), issue.toMap().get("issueId"));
        assertTrue(issue.toMap().toString().contains("expectedType"));
        assertThrows(UnsupportedOperationException.class, () -> issue.toMap().put("code", "other"));
        var legacy = new StudioDiagnostic("OLD", DiagnosticSeverity.INFO, "legacy");
        assertEquals(legacy.toMap().get("issueId"), legacy.toMap().get("issueId"));
        var additive =
                new StudioDiagnostic(
                        "PARTIAL",
                        DiagnosticSeverity.INFO,
                        "custom details",
                        Map.of("facts", Map.of("observed", 1)));
        assertEquals(additive.toMap().get("issueId"), additive.toMap().get("issueId"));
        assertEquals(additive.toMap(), StudioDiagnostic.fromMap(additive.toMap()).toMap());
        assertNull(
                ((Map<?, ?>) DiagnosticValues.legacySummary("build").get("counts")).get("errors"));
    }
}
