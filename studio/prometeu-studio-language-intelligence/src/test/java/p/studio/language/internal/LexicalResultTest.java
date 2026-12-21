package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.compiler.services.FrontendLexicalToken;
import p.studio.language.api.LexicalResult;
import p.studio.language.api.LexicalSegment;

class LexicalResultTest {
    private static FrontendLexicalScanner scanner() {
        return new FrontendLexicalScanner() {
            public boolean supportsLineBasedRestart() {
                return true;
            }

            public List<FrontendLexicalToken> scan(
                    String text, int offset, Runnable check, Predicate<FrontendLexicalToken> stop) {
                var tokens = new ArrayList<FrontendLexicalToken>();
                for (int i = offset; i < text.length(); i++) {
                    check.run();
                    var token = new FrontendLexicalToken(i, i + 1, "character");
                    tokens.add(token);
                    if (stop.test(token)) break;
                }
                return tokens;
            }
        };
    }

    @Test
    void incrementalResultIdentifiesItsBaseAndProvenSuffix() {
        var document = new IncrementalLexicalDocument(scanner());
        var full = document.analyzeResult("ab\ncd\nef\ngh", () -> {});
        assertNull(full.base());
        var result = document.updateResult("ab\ncd\nefX\ngh", 8, 0, 1, () -> {});
        assertEquals("ab\ncd\nef\ngh", result.base());
        assertTrue(result.start() > 0);
        assertTrue(result.convergence() > result.start());
        assertEquals(
                result.base().substring(result.baseConvergence()),
                result.text().substring(result.convergence()));
        assertEquals(
                new IncrementalLexicalDocument(scanner()).analyze(result.text(), () -> {}),
                result.segments());
        assertThrows(UnsupportedOperationException.class, () -> result.segments().clear());
    }

    @Test
    void cancellationDoesNotAdvanceBaseAndDiscontinuityFallsBack() {
        var document = new IncrementalLexicalDocument(scanner());
        document.analyzeResult("ab\ncd\nef", () -> {});
        assertThrows(
                CancellationException.class,
                () ->
                        document.updateResult(
                                "ab\ncd\neXf",
                                7,
                                0,
                                1,
                                () -> {
                                    throw new CancellationException();
                                }));
        assertEquals("ab\ncd\nef", document.updateResult("ab\ncd\neYf", 7, 0, 1, () -> {}).base());
        assertNull(document.updateResult("unrelated", 0, 0, 0, () -> {}).base());
    }

    @Test
    void convergenceRequiresMatchingStyleKey() {
        FrontendLexicalScanner styled =
                new FrontendLexicalScanner() {
                    public boolean supportsLineBasedRestart() {
                        return true;
                    }

                    public List<FrontendLexicalToken> scan(
                            String text,
                            int offset,
                            Runnable check,
                            Predicate<FrontendLexicalToken> stop) {
                        var tokens = new ArrayList<FrontendLexicalToken>();
                        for (int i = offset; i < text.length(); i++) {
                            var token =
                                    new FrontendLexicalToken(
                                            i, i + 1, "character", text.substring(0, 1));
                            tokens.add(token);
                            if (stop.test(token)) break;
                        }
                        return tokens;
                    }
                };
        var document = new IncrementalLexicalDocument(styled);
        document.analyzeResult("abc", () -> {});
        var result = document.updateResult("xbc", 0, 1, 1, () -> {});
        assertEquals(-1, result.convergence());
        assertTrue(result.segments().stream().allMatch(segment -> "x".equals(segment.styleKey())));
    }

    @Test
    void rejectsFalseBaseOrConvergence() {
        var segments = List.of(new LexicalSegment(0, 3, "plain"));
        assertThrows(
                IllegalArgumentException.class,
                () -> new LexicalResult("abc", "xyz", 1, 3, -1, -1, segments));
        assertThrows(
                IllegalArgumentException.class,
                () -> new LexicalResult("abc", "abd", 0, 2, 2, 2, segments));
    }
}
