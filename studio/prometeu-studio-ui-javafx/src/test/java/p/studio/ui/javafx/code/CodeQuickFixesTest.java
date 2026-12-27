package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.language.api.Diagnostic;
import p.studio.language.api.DiagnosticLocation;
import p.studio.language.api.QuickFix;

class CodeQuickFixesTest {
    private static Diagnostic issue(String identity) {
        var path = Path.of("main.pbs");
        return new Diagnostic(
                Optional.of(new DiagnosticLocation(path, 2, 3)),
                "ERROR",
                "duplicate",
                "analysis",
                "duplicate",
                Map.of(),
                "Duplicate",
                path,
                "PROJECT",
                identity,
                List.of());
    }

    @Test
    void rejectsUnrequestedDiagnosticAndInvalidUtf16Boundaries() {
        var diagnostic = issue("current");
        var requested = List.of(diagnostic);
        String text = "🚀xx";
        assertTrue(
                CodeQuickFixes.valid(
                        text, requested, new QuickFix(diagnostic, "Remove", 2, 3, "")));
        assertFalse(
                CodeQuickFixes.valid(
                        text, requested, new QuickFix(issue("other"), "Remove", 2, 3, "")));
        assertFalse(
                CodeQuickFixes.valid(
                        text, requested, new QuickFix(diagnostic, "Remove", 1, 3, "")));
        assertFalse(
                CodeQuickFixes.valid(
                        text, requested, new QuickFix(diagnostic, "Remove", 2, 5, "")));
        assertFalse(
                CodeQuickFixes.valid(
                        text, requested, new QuickFix(diagnostic, "Replace", 2, 3, "x")));
    }
}
