package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import p.studio.language.api.IndentationLanguage;

class CodeIndentationTest {
    @Test
    void rapidEditsKeepTheCheckpointForAnOpeningBeforeItsCloserInALargeDocument() {
        int lineStart = 128 * 1024;
        var checkpoint = CodeIndentation.advance(snapshot(lineStart), null, lineStart, "", "a");
        checkpoint = CodeIndentation.advance(null, checkpoint, lineStart, "", "[");

        assertEquals(
                2,
                CodeIndentation.enterLevel(null, checkpoint, "  a[]", lineStart, lineStart + 4)
                        .orElseThrow());
        assertTrue(
                CodeIndentation.enterLevel(null, checkpoint, "  // [", lineStart, lineStart + 6)
                        .isEmpty());
        assertNull(CodeIndentation.advance(null, checkpoint, lineStart, "", "\n"));
        assertNull(CodeIndentation.advance(null, checkpoint, 0, "", "["));
        assertTrue(
                CodeIndentation.enterLevel(null, null, "  a[]", lineStart, lineStart + 4)
                        .isEmpty());
    }

    @Test
    void providerFailureLeavesThePlainEnterFallbackAndUsableLexicalResult() {
        IndentationLanguage failing =
                (source, cancelled) -> {
                    throw new IllegalStateException("layout unavailable");
                };
        assertNull(CodeLanguagePresentation.prepareIndentation(failing, "", () -> false));
        assertTrue(
                CodeIndentation.resolve(() -> failing.prepare("", () -> false).afterOpening(0))
                        .isEmpty());
    }

    @Test
    void markupPaintAlsoCarriesTheOptionalLanguageLayout() {
        String text = "{\"key\": true}";
        var layout = snapshot(0);
        var paint =
                CodeLanguagePresentation.scanMarkup(
                        text,
                        "json",
                        (source, cancelled) -> {
                            assertEquals(text, source);
                            return layout;
                        },
                        () -> false);
        assertSame(layout, paint.layout());
        assertTrue(paint.markup().stream().anyMatch(span -> span.start() == 1));

        var paintWithoutLayout =
                CodeLanguagePresentation.scanMarkup(
                        text,
                        "json",
                        (source, cancelled) -> {
                            throw new IllegalStateException("layout unavailable");
                        },
                        () -> false);
        assertNull(paintWithoutLayout.layout());
        assertEquals(paint.markup(), paintWithoutLayout.markup());
    }

    private static IndentationLanguage.Snapshot snapshot(int lineStart) {
        return new IndentationLanguage.Snapshot() {
            @Override
            public OptionalInt afterOpening(int offset) {
                return OptionalInt.empty();
            }

            @Override
            public OptionalInt beforeClosing(int offset, String character) {
                return OptionalInt.empty();
            }

            @Override
            public OptionalInt afterInsertingOpening(int offset, String character) {
                return OptionalInt.empty();
            }

            @Override
            public OptionalInt afterEditingLine(int start, String prefix) {
                return lineStart == start && prefix.equals("  a[")
                        ? OptionalInt.of(2)
                        : OptionalInt.empty();
            }
        };
    }
}
