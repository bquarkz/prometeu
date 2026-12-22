package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import org.fxmisc.richtext.model.PlainTextChange;
import org.junit.jupiter.api.Test;
import p.studio.editor.CodeTextSplice;

class CodeDiagnosticEditsTest {
    @Test
    void retainsUntouchedRangesAcrossSuccessiveEditsAndDropsOverlap() {
        var range = new CodeDiagnosticRange(5, 8);
        var shifted = CodeDiagnosticEdits.map(range, new CodeTextSplice(1, 2, "abc"));
        assertEquals(new CodeDiagnosticRange(7, 10), shifted);
        assertEquals(shifted, CodeDiagnosticEdits.map(shifted, new CodeTextSplice(11, 12, "")));
        assertNull(CodeDiagnosticEdits.map(shifted, new CodeTextSplice(8, 9, "x")));
        assertNull(
                CodeDiagnosticEdits.map(
                        new CodeDiagnosticRange(5, 5), new CodeTextSplice(5, 5, "x")));
        assertEquals(
                new CodeDiagnosticRange(-1, -1),
                CodeDiagnosticEdits.map(
                        new CodeDiagnosticRange(-1, -1), new CodeTextSplice(0, 0, "x")));
    }

    @Test
    void exactEditDistinguishesRepeatedCharacters() {
        var first = new PlainTextChange(0, "a", "");
        var second = new PlainTextChange(1, "a", "");
        assertTrue(CodeLanguagePresentation.matchesChange("aa", "a", first));
        assertTrue(CodeLanguagePresentation.matchesChange("aa", "a", second));
        assertNull(
                CodeDiagnosticEdits.map(
                        new CodeDiagnosticRange(0, 1),
                        new CodeTextSplice(first.getPosition(), first.getPosition() + 1, "")));
        assertEquals(
                new CodeDiagnosticRange(0, 1),
                CodeDiagnosticEdits.map(
                        new CodeDiagnosticRange(0, 1),
                        new CodeTextSplice(second.getPosition(), second.getPosition() + 1, "")));
    }

    @Test
    void discardsTouchedRangesButPreservesBoundaryAndEofRanges() {
        var span = new CodeDiagnosticRange(3, 7);
        assertNull(CodeDiagnosticEdits.map(span, new CodeTextSplice(4, 4, "insert")));
        assertNull(CodeDiagnosticEdits.map(span, new CodeTextSplice(2, 4, "")));
        assertNull(CodeDiagnosticEdits.map(span, new CodeTextSplice(6, 8, "")));
        assertEquals(
                new CodeDiagnosticRange(5, 9),
                CodeDiagnosticEdits.map(span, new CodeTextSplice(3, 3, "xx")));
        assertEquals(span, CodeDiagnosticEdits.map(span, new CodeTextSplice(7, 7, "x")));
        assertEquals(
                new CodeDiagnosticRange(8, 8),
                CodeDiagnosticEdits.map(
                        new CodeDiagnosticRange(7, 7), new CodeTextSplice(0, 0, "x")));
    }
}
