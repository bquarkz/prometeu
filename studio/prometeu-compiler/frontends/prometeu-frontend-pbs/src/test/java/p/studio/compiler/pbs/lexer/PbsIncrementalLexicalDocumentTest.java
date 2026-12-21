package p.studio.compiler.pbs.lexer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import p.studio.compiler.PbsFrontendProvider;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LexicalDocument;
import p.studio.language.composition.FrontendLanguages;

class PbsIncrementalLexicalDocumentTest {
    private static final Runnable NOOP = () -> {};

    private static LexicalDocument document() {
        return FrontendLanguages.provider(
                        "pbs", new PbsFrontendProvider().lexicalScanner().orElseThrow())
                .lexical()
                .orElseThrow()
                .create();
    }

    @Test
    void scannerStylesReservedWordsAndLeavesUnknownIdentifiersUnstyled() {
        String text = "void optional result mystery true + (";
        var tokens = new PbsFrontendLexicalScanner().scan(text, 0, NOOP, token -> false);
        var styles =
                tokens.stream()
                        .collect(
                                Collectors.toMap(
                                        token -> text.substring(token.start(), token.end()),
                                        token ->
                                                token.styleKey() == null
                                                        ? "none"
                                                        : token.styleKey()));
        assertEquals("pbs-builtin-type", styles.get("void"));
        assertEquals("pbs-builtin-type", styles.get("optional"));
        assertEquals("pbs-builtin-type", styles.get("result"));
        assertEquals("none", styles.get("mystery"));
        assertEquals("pbs-literal", styles.get("true"));
        assertEquals("pbs-operator", styles.get("+"));
        assertEquals("pbs-punctuation", styles.get("("));
    }

    @Test
    void incrementalMatchesFullAnalysisAcrossLookaheadAndUnicodeEdits() {
        var document = document();
        var text = "\ufeff@@assets.foo/longname\nlet x = 1..2\n\"\"\n😀 end";
        document.analyze(text, NOOP);
        for (String replacement :
                List.of(
                        "@@assets.foo/longname:\nlet x = 1..2\n\"\"\n😀 end",
                        "@@assets.foo/longname:\nlet x = 1.2\n\"\"\"\n😀 end",
                        "@@assets.foo/longname:hello\nlet x = 1.2\n\"\"\"x\"\"\"\n😀 end")) {
            var next = "\ufeff" + replacement;
            int start = 0;
            while (start < text.length()
                    && start < next.length()
                    && text.charAt(start) == next.charAt(start)) start++;
            int oldEnd = text.length(), newEnd = next.length();
            while (oldEnd > start
                    && newEnd > start
                    && text.charAt(oldEnd - 1) == next.charAt(newEnd - 1)) {
                oldEnd--;
                newEnd--;
            }
            var incremental = document.update(next, start, oldEnd - start, newEnd - start, NOOP);
            assertEquals(document().analyze(next, NOOP), incremental);
            text = next;
        }
    }

    @Test
    void editsAtEveryBoundaryMatchFreshAnalysis() {
        for (String initial :
                List.of(
                        "@@assets.foo/longname\nlet n = 12..3\nnext",
                        "\ufeff\"\" open\nmore \"\"\" close\n😀 end",
                        "  // comment\nfoo + bar\n")) {
            for (int position = 0; position <= initial.length(); position++) {
                if (position > 0
                        && position < initial.length()
                        && Character.isHighSurrogate(initial.charAt(position - 1))
                        && Character.isLowSurrogate(initial.charAt(position))) continue;
                for (String inserted : List.of(":", "\"", ".", "\n", "😀", "")) {
                    var document = document();
                    document.analyze(initial, NOOP);
                    var next =
                            initial.substring(0, position) + inserted + initial.substring(position);
                    assertEquals(
                            document().analyze(next, NOOP),
                            document.update(next, position, 0, inserted.length(), NOOP),
                            "insert at " + position + " in " + initial);
                }
                if (position < initial.length()) {
                    int width = Character.charCount(initial.codePointAt(position));
                    var document = document();
                    document.analyze(initial, NOOP);
                    var next =
                            initial.substring(0, position)
                                    + "z"
                                    + initial.substring(position + width);
                    assertEquals(
                            document().analyze(next, NOOP),
                            document.update(next, position, width, 1, NOOP),
                            "replace at " + position + " in " + initial);
                }
            }
        }
    }

    @Test
    void documentsKeepIndependentState() {
        var first = document();
        var second = document();
        first.analyze("let a = 1", NOOP);
        second.analyze("\"unfinished", NOOP);
        first.update("let a = 2", 8, 1, 1, NOOP);
        assertEquals(
                document().analyze("\"finished\"", NOOP),
                second.update("\"finished\"", 1, 10, 9, NOOP));
    }

    @Test
    void cancelledUpdateLeavesPreviousSnapshotIntact() {
        var document = document();
        var original = "let x = 1\nlet y = 2";
        document.analyze(original, NOOP);
        var next = "let x = 3\nlet y = 2";
        assertThrows(
                IllegalStateException.class,
                () ->
                        document.update(
                                next,
                                8,
                                1,
                                1,
                                () -> {
                                    throw new IllegalStateException();
                                }));
        assertEquals(document().analyze(next, NOOP), document.update(next, 8, 1, 1, NOOP));
    }

    @Test
    void segmentsCoverInvalidWhitespaceAndSupplementaryCharacters() {
        var text = "\ufeff  & 😀 \"open";
        var segments = document().analyze(text, NOOP);
        int offset = 0;
        for (var segment : segments) {
            assertEquals(offset, segment.start());
            assertTrue(segment.end() > segment.start());
            offset = segment.end();
        }
        assertEquals(text.length(), offset);
    }

    @Test
    void catalogRejectsDuplicatesAndDocumentCloses() {
        var provider =
                FrontendLanguages.provider(
                        "pbs", new PbsFrontendProvider().lexicalScanner().orElseThrow());
        assertThrows(
                IllegalArgumentException.class,
                () -> new LanguageCatalog(List.of(provider, provider)));
        var document = provider.lexical().orElseThrow().create();
        document.close();
        assertThrows(IllegalStateException.class, () -> document.analyze("x", NOOP));
    }
}
