package p.studio.core.shipper;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import p.studio.api.diagnostic.DiagnosticValues;

class DiagnosticViewsTest {
    @Test
    void wholeIssueCountLimitPreservesOriginalCountsAndEvaluation() {
        var input = new ArrayList<Map<String, Object>>();
        for (int at = 0; at < 1030; at++)
            input.add(DiagnosticValues.issue("FAIL", "ERROR", "failure " + at));
        var bounded = DiagnosticViews.view(input, "build", "failed", List.of(), "partial");
        assertEquals(1024, bounded.issues().size());
        assertEquals(1030L, ((Map<?, ?>) bounded.summary().get("counts")).get("errors"));
        assertEquals("failed", bounded.summary().get("validationStatus"));
        assertTrue(bounded.summary().toString().contains("LIMIT_EXCEEDED"));
        assertThrows(
                UnsupportedOperationException.class, () -> bounded.issues().getFirst().clear());
    }

    @Test
    void utf8BudgetNeverTruncatesOrSkipsAnOversizedIssue() throws Exception {
        var first = DiagnosticValues.issue("FIRST", "ERROR", "small");
        var large = DiagnosticValues.issue("LARGE", "ERROR", "😀".repeat(300_000));
        var last = DiagnosticValues.issue("LAST", "WARNING", "small");
        var bounded =
                DiagnosticViews.view(
                        List.of(first, large, last), "build", "rejected", List.of(), "partial");
        assertEquals(List.of(first), bounded.issues());
        assertTrue(new ObjectMapper().writeValueAsBytes(bounded.issues()).length <= 1024 * 1024);
        assertEquals(2L, ((Map<?, ?>) bounded.summary().get("counts")).get("errors"));
        assertEquals(1L, ((Map<?, ?>) bounded.summary().get("counts")).get("warnings"));
    }
}
