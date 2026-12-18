package p.studio.compiler.pbs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendFoldingRange;
import p.studio.compiler.services.FrontendSelectionRange;

class PbsStructureRangesTest {
    private static final String SOURCE =
            """
            [Doc(markdown = \"\"\"
            hello
            \"\"\")]
            fn length(value: int) -> int {
              return value;
            }
            """;

    @Test
    void foldingUsesDeclarationBodyParameterListAndDocText() {
        final var ranges = PbsStructureRanges.foldingRanges(SOURCE);
        final var slices = ranges.stream().map(range -> slice(SOURCE, range)).toList();

        assertTrue(slices.stream().anyMatch(slice -> slice.contains("hello")), slices.toString());
        assertTrue(
                slices.stream().anyMatch(slice -> slice.equals("(value: int)")), slices.toString());
        assertTrue(slices.stream().anyMatch(slice -> slice.startsWith("{")), slices.toString());
        assertTrue(
                slices.stream().anyMatch(slice -> slice.contains("fn length")), slices.toString());
    }

    @Test
    void selectionGrowsFromIdentifierToBlockToDeclaration() {
        final int marker = SOURCE.indexOf("return value");
        assertTrue(marker >= 0, SOURCE);
        final int offset = marker + "return ".length();
        final var selections = PbsStructureRanges.selectionRanges(SOURCE, List.of(offset));
        assertEquals(1, selections.size(), "offset " + offset);
        final FrontendSelectionRange selection = selections.getFirst();

        assertEquals("value", slice(SOURCE, selection.startOffset(), selection.endOffset()));
        assertNotNull(selection.parent());
        assertTrue(
                slice(SOURCE, selection.parent().startOffset(), selection.parent().endOffset())
                        .startsWith("{"));
        assertNotNull(selection.parent().parent());
        assertTrue(
                slice(
                                SOURCE,
                                selection.parent().parent().startOffset(),
                                selection.parent().parent().endOffset())
                        .contains("fn length"));
    }

    @Test
    void unmatchedBraceFoldsThroughTheEndOfTheText() {
        final String broken =
                """
                fn broken() -> void {
                  let x: int = 1;
                """;
        final int textEnd = broken.getBytes(StandardCharsets.UTF_8).length;
        final var ranges = PbsStructureRanges.foldingRanges(broken);

        assertTrue(
                ranges.stream()
                        .anyMatch(range ->
                                range.endOffset() == textEnd
                                        && slice(broken, range).startsWith("{")));
    }

    private static String slice(final String text, final FrontendFoldingRange range) {
        return slice(text, range.startOffset(), range.endOffset());
    }

    private static String slice(final String text, final int start, final int end) {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return new String(bytes, start, end - start, StandardCharsets.UTF_8);
    }
}
