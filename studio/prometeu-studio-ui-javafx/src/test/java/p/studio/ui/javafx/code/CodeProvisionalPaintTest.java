package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.editor.CodeTextSplice;

class CodeProvisionalPaintTest {
    @Test
    void mapsLastFullPaintThroughSuccessiveEditsEvenAfterPartialInvalidation() {
        var paint =
                List.of(
                        new CodeMarkup.Span(0, 3, "code-token-a"),
                        new CodeMarkup.Span(5, 9, "code-token-b"));
        var first = CodeProvisionalPaint.after(paint, new CodeTextSplice(6, 6, "XY"));
        assertEquals(
                List.of(
                        new CodeMarkup.Span(0, 3, "code-token-a"),
                        new CodeMarkup.Span(5, 6, "code-token-b"),
                        new CodeMarkup.Span(8, 11, "code-token-b")),
                first);
        var second = CodeProvisionalPaint.after(first, new CodeTextSplice(0, 1, ""));
        assertEquals(
                List.of(
                        new CodeMarkup.Span(0, 2, "code-token-a"),
                        new CodeMarkup.Span(4, 5, "code-token-b"),
                        new CodeMarkup.Span(7, 10, "code-token-b")),
                second);
    }

    @Test
    void lexicalUpdatePreservesDiagnosticsAndOtherStyles() {
        var previous = List.of("code-token-old", "code-diagnostic-error", "custom");
        assertEquals(
                List.of("code-diagnostic-error", "custom", "code-token-new"),
                CodeVisualSpans.mergeStyles(List.of("code-token-new"), previous, false));
        assertEquals(
                List.of("custom", "code-token-new"),
                CodeVisualSpans.mergeStyles(List.of("code-token-new"), previous, true));
    }

    @Test
    void deletedTextCannotBeRepainted() {
        var paint = List.of(new CodeMarkup.Span(1, 8, "code-token-a"));
        assertEquals(
                List.of(
                        new CodeMarkup.Span(1, 2, "code-token-a"),
                        new CodeMarkup.Span(3, 5, "code-token-a")),
                CodeProvisionalPaint.after(paint, new CodeTextSplice(2, 6, "x")));
    }
}
