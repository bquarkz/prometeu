package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.language.api.StructuralSelectionRange;
import p.studio.ui.javafx.code.CodeSelectionRanges.Selection;

class CodeSelectionRangesTest {
    @Test
    void expandsAnAcronymAndUnderscoreSeparatedIdentifierBeforeStructure() {
        var text = "𐐀HTTPServer_name()";
        var call = new StructuralSelectionRange(0, text.length());
        assertEquals(
                List.of(
                        new StructuralSelectionRange(6, 12),
                        new StructuralSelectionRange(0, 17),
                        call),
                CodeSelectionRanges.chain(text, new Selection(8, 8), List.of(call), true));
        assertEquals(
                List.of(
                        new StructuralSelectionRange(13, 17),
                        new StructuralSelectionRange(0, 17),
                        call),
                CodeSelectionRanges.chain(text, new Selection(15, 15), List.of(call), true));
    }

    @Test
    void fallbackOffersOnlyTheWholeWordAndDocument() {
        var text = "myValue = y";
        assertEquals(
                List.of(new StructuralSelectionRange(0, 7), new StructuralSelectionRange(0, 11)),
                CodeSelectionRanges.chain(text, new Selection(5, 5), List.of(), false));
    }

    @Test
    void dropsCrossedRangesAndInvalidUnicodeOffsetsAndKeepsDirection() {
        var text = "𐐀 a-b c-d?";
        var initial = new Selection(7, 6);
        var inner = new StructuralSelectionRange(3, 8);
        var outer = new StructuralSelectionRange(0, 10);
        var chain =
                CodeSelectionRanges.chain(
                        text,
                        initial,
                        List.of(
                                new StructuralSelectionRange(1, 7),
                                new StructuralSelectionRange(5, 11),
                                inner,
                                outer,
                                inner),
                        false);
        assertEquals(List.of(inner, outer, new StructuralSelectionRange(0, 11)), chain);
        assertEquals(new Selection(8, 3), initial.expand(chain.getFirst()));
    }

    @Test
    void excludesStructuralRangesEndingAtTheCaretButKeepsThePreviousWord() {
        var text = "(word + x";
        var beforeCaret = new StructuralSelectionRange(0, 5);
        var enclosing = new StructuralSelectionRange(0, 8);
        var document = new StructuralSelectionRange(0, 9);
        assertEquals(
                List.of(new StructuralSelectionRange(1, 5), enclosing, document),
                CodeSelectionRanges.chain(
                        text, new Selection(5, 5), List.of(beforeCaret, enclosing), true));
        assertEquals(
                List.of(new StructuralSelectionRange(1, 5), beforeCaret, enclosing, document),
                CodeSelectionRanges.chain(
                        text, new Selection(3, 5), List.of(beforeCaret, enclosing), true));
    }

    @Test
    void rejectsAnInitialSelectionThatSplitsASurrogatePair() {
        assertEquals(
                List.of(), CodeSelectionRanges.chain("𐐀", new Selection(0, 1), List.of(), false));
    }

    @Test
    void keepsCombiningMarksWithThePrecedingLetter() {
        var text = "a\u0301B;";
        assertEquals(
                List.of(
                        new StructuralSelectionRange(0, 2),
                        new StructuralSelectionRange(0, 3),
                        new StructuralSelectionRange(0, 4)),
                CodeSelectionRanges.chain(text, new Selection(1, 1), List.of(), true));
    }
}
