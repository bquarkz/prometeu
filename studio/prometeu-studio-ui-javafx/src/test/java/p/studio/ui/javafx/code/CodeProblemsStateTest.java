package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.language.api.HighlightSourceRole;

class CodeProblemsStateTest {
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
}
