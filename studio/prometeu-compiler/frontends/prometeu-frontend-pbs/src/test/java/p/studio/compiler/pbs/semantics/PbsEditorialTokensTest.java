package p.studio.compiler.pbs.semantics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class PbsEditorialTokensTest {
    @Test
    void completionAndSignatureQueriesKeepTheirOwnOffsetBoundaries() {
        String source = "call(123, // comment\n\"literal\")";
        var tokens = new PbsEditorialTokens(source, () -> {});
        int number = source.indexOf("123") + 1;
        int commentEnd = source.indexOf('\n');
        int literal = source.indexOf("literal");

        assertTrue(tokens.inCompletionLiteralOrComment(number));
        assertFalse(tokens.inSignatureLiteralOrComment(number));
        assertTrue(tokens.inCompletionLiteralOrComment(commentEnd));
        assertFalse(tokens.inSignatureLiteralOrComment(commentEnd));
        assertTrue(tokens.inCompletionLiteralOrComment(literal));
        assertTrue(tokens.inSignatureLiteralOrComment(literal));
    }

    @Test
    void unterminatedLiteralsIncludeTheCaretAtTheEndOfTheDocument() {
        for (String source : List.of("call(\"incomplete", "\"\"\"incomplete")) {
            var tokens = new PbsEditorialTokens(source, () -> {});
            assertTrue(tokens.inCompletionLiteralOrComment(source.length()));
            assertTrue(tokens.inSignatureLiteralOrComment(source.length()));
        }
    }

    @Test
    void navigationSkipsCommentsAndCompletionIncludesTheIdentifierEnd() {
        String source = "this. // comment\nmember";
        var tokens = new PbsEditorialTokens(source, () -> {});
        int memberIndex = tokens.identifierTokenIndexAt(source.indexOf("member"));

        assertEquals(".", tokens.token(tokens.previousSignificantTokenIndex(memberIndex)).lexeme());
        assertEquals(List.of("this", "member"), tokens.resolveChainSegmentsEndingAt(memberIndex));
        assertEquals("member", tokens.completionWord(source.length()).lexeme());
        assertNull(tokens.identifierTokenIndexAt(source.length()));
    }
}
