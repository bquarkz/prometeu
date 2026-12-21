package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.compiler.services.FrontendLexicalToken;
import p.studio.language.api.LexicalSegment;

class FrontendLexicalLanguageTest {
    @Test
    void restartIncludesCrossingTokenAndPrecedingTokens() {
        FrontendLexicalScanner scanner =
                new FrontendLexicalScanner() {
                    public boolean supportsLineBasedRestart() {
                        return true;
                    }

                    public List<FrontendLexicalToken> scan(
                            String text,
                            int offset,
                            Runnable check,
                            Predicate<FrontendLexicalToken> stop) {
                        return List.of();
                    }
                };
        var language = new FrontendLexicalLanguage(scanner);
        var segments =
                List.of(
                        new LexicalSegment(0, 2, "a"),
                        new LexicalSegment(2, 4, "a"),
                        new LexicalSegment(4, 8, "comment"),
                        new LexicalSegment(8, 10, "a"),
                        new LexicalSegment(10, 12, "a"));
        assertEquals(0, language.safeRestart("ab\ncd\nef\ngh\n", segments, 10));
    }

    @Test
    void unsupportedScannerAlwaysFallsBackToStart() {
        FrontendLexicalScanner scanner = (text, offset, check, stop) -> List.of();
        assertEquals(0, new FrontendLexicalLanguage(scanner).safeRestart("a\nb\nc", List.of(), 4));
    }
}
