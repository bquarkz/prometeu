package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.fxmisc.richtext.model.PlainTextChange;
import org.junit.jupiter.api.Test;
import p.studio.editor.CodeTextSplice;
import p.studio.language.api.HighlightSpan;

class CodeHighlightLayersTest {
    @Test
    void mapsRepeatedTextAtTheActualInsertionPoint() {
        var change = new PlainTextChange(0, "", "a");
        var spans = List.of(new CodeMarkup.Span(1, 3, "code-token-function"));
        assertEquals(
                List.of(new CodeMarkup.Span(2, 4, "code-token-function")),
                CodeProvisionalPaint.after(spans, CodeTextSplice.fromChange(change)));
    }

    @Test
    void retainsStructuralColorsAcrossConsecutiveEditsWhileAnalysisIsPending() {
        var structural = List.of(new CodeMarkup.Span(4, 8, "code-token-function"));
        structural =
                CodeProvisionalPaint.after(
                        structural, CodeTextSplice.between("aaaabbbb", "xaaaabbbb"));
        structural =
                CodeProvisionalPaint.after(
                        structural, CodeTextSplice.between("xaaaabbbb", "xyaaaabbbb"));
        assertEquals(List.of(new CodeMarkup.Span(6, 10, "code-token-function")), structural);
        assertEquals(
                List.of(
                        new CodeMarkup.Span(0, 6, "code-token-id"),
                        new CodeMarkup.Span(6, 10, "code-token-function")),
                CodeHighlightLayers.composeResolved(
                        List.of(new CodeMarkup.Span(0, 10, "code-token-id")), structural));
    }

    @Test
    void overlaysConfirmedColorsAndKeepsLexicalFallback() {
        var lexical = List.of(new CodeMarkup.Span(0, 6, "code-token-identifier"));
        var result =
                CodeHighlightLayers.compose(
                        "abcdef",
                        lexical,
                        List.of(
                                new HighlightSpan(1, 3, "field"),
                                new HighlightSpan(4, 6, "unknown")),
                        kind -> kind.equals("field") ? "code-token-field" : null);
        assertEquals(
                List.of(
                        new CodeMarkup.Span(0, 1, "code-token-identifier"),
                        new CodeMarkup.Span(1, 3, "code-token-field"),
                        new CodeMarkup.Span(3, 6, "code-token-identifier")),
                result);
    }

    @Test
    void rejectsSurrogateBoundariesAndAmbiguousOverlaps() {
        var lexical = List.of(new CodeMarkup.Span(0, 4, "code-token-identifier"));
        assertEquals(
                lexical,
                CodeHighlightLayers.compose(
                        "a😀b",
                        lexical,
                        List.of(new HighlightSpan(1, 2, "field")),
                        kind -> "code-token-field"));
        assertEquals(
                lexical,
                CodeHighlightLayers.compose(
                        "a😀b",
                        lexical,
                        List.of(new HighlightSpan(0, 3, "field"), new HighlightSpan(1, 4, "field")),
                        kind -> "code-token-field"));
    }
}
