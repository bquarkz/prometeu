package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.language.api.Diagnostic;
import p.studio.language.api.HighlightSourceRole;

class CodeProblemsStateTest {
    @Test
    void quickFixRequiresCurrentCompleteDiagnostics() {
        assertTrue(CodeProblems.permitsQuickFix(CodeProblems.State.AVAILABLE));
        for (var state : CodeProblems.State.values()) {
            if (state != CodeProblems.State.AVAILABLE) {
                assertFalse(CodeProblems.permitsQuickFix(state), state.name());
            }
        }
    }

    @Test
    void unavailableDocumentCannotReturnToPendingWithoutAvailability() {
        assertEquals(CodeProblems.State.UNAVAILABLE, CodeProblems.pendingForDocument(false));
        assertEquals(CodeProblems.State.PENDING, CodeProblems.pendingForDocument(true));
    }

    @Test
    void staleContextRetiresConfirmedStateAndMarksRetainedRows() {
        assertEquals(
                CodeProblems.State.PENDING,
                CodeProblems.revalidate(CodeProblems.State.AVAILABLE, false));
        assertEquals(
                CodeProblems.State.PENDING,
                CodeProblems.revalidate(CodeProblems.State.PARTIAL, false));
        assertEquals(
                CodeProblems.State.AVAILABLE,
                CodeProblems.revalidate(CodeProblems.State.AVAILABLE, true));
        for (var state :
                new CodeProblems.State[] {
                    CodeProblems.State.PENDING,
                    CodeProblems.State.FAILED,
                    CodeProblems.State.CANCELLED,
                    CodeProblems.State.UNAVAILABLE
                }) {
            assertTrue(CodeProblems.provisional(state, true));
            assertFalse(CodeProblems.provisional(state, false));
        }
        assertFalse(CodeProblems.provisional(CodeProblems.State.AVAILABLE, true));
    }

    @Test
    void unknownRoleCannotBeParsedAsOrdinarySource() {
        assertFalse(CodeLanguagePresentation.diagnosticRoleKnown(HighlightSourceRole.UNKNOWN));
        assertTrue(CodeLanguagePresentation.diagnosticRoleKnown(HighlightSourceRole.SOURCE));
        assertTrue(
                CodeLanguagePresentation.diagnosticRoleKnown(HighlightSourceRole.MODULE_SURFACE));
    }

    @Test
    void failuresCannotPublishAfterCapturedContextChanges() {
        assertFalse(CodeLanguagePresentation.acceptDiagnosticPublication(false, false, true));
        assertFalse(CodeLanguagePresentation.acceptDiagnosticPublication(true, true, false));
        assertTrue(CodeLanguagePresentation.acceptDiagnosticPublication(true, true, true));
        assertTrue(CodeLanguagePresentation.acceptDiagnosticPublication(true, false, false));
    }

    @Test
    void modernDiagnosticsCannotInvokeLegacyQuickFix() {
        var diagnostic =
                new Diagnostic(
                        Optional.empty(),
                        "ERROR",
                        "E",
                        "parse",
                        "",
                        Map.of(),
                        "error",
                        Path.of("main.pbs"),
                        "PROJECT",
                        "id",
                        List.of());
        var problem = new CodeProblems.Problem(null, -1, -1, null, diagnostic);
        assertFalse(CodeProblems.permitsQuickFix(CodeProblems.State.AVAILABLE, problem));
        assertTrue(
                CodeProblems.permitsQuickFix(
                        CodeProblems.State.AVAILABLE, new CodeProblems.Problem(null, 0, 0, null)));
    }
}
