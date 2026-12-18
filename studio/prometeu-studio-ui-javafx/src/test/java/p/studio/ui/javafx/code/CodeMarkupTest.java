package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class CodeMarkupTest {
    @Test
    void colorsEscapesAndStartsFreshOnTheNextNdjsonLine() {
        var source =
                "{\"😀\": \"an \\\"escaped\\\" value\", \"n\": -12e+3}\n"
                        + "{\"bad\": \"unterminated\n{\"next\": false}\n";
        var spans = CodeMarkup.scan(source, CodeMarkup.language("events.NDJSON"));
        assertTrue(match(source, spans, "\"😀\"", "property"));
        assertTrue(match(source, spans, "\"an \\\"escaped\\\" value\"", "string"));
        assertTrue(match(source, spans, "-12e+3", "number"));
        assertTrue(match(source, spans, "\"unterminated", "string"));
        assertTrue(match(source, spans, "\"next\"", "property"));
        assertTrue(match(source, spans, "false", "keyword"));
        assertOrderedRanges(source, spans);
        assertNull(CodeMarkup.language("sample.pbs"));
    }

    @Test
    void markdownKeepsCodeFencesAndInlineMarkersAsLiteralSource() {
        var text =
                "# Title\n**bold** and `code` and [link](https://example.test)\n\n"
                        + "~~~text\n# inside a fence\n**still code**";
        var spans = CodeMarkup.scan(text, CodeMarkup.language("notes.MD"));
        assertTrue(match(text, spans, "# Title", "heading"));
        assertTrue(match(text, spans, "**bold**", "emphasis"));
        assertTrue(match(text, spans, "`code`", "string"));
        assertTrue(match(text, spans, "[link](https://example.test)", "link"));
        assertTrue(match(text, spans, "# inside a fence", "string"));
        assertTrue(match(text, spans, "**still code**", "string"));
        assertOrderedRanges(text, spans);
    }

    @Test
    void largeMarkupProducesBoundedRangesAndKeepsTheLeadingToken() {
        var text = "{\"first\": true}\n".repeat(100_000);
        var spans = CodeMarkup.scan(text, "json");
        assertTrue(match(text, spans, "\"first\"", "property"));
        assertTrue(spans.size() < 100_000);
        assertOrderedRanges(text, spans);
    }

    private static boolean match(
            String original, List<CodeMarkup.Span> spans, String token, String role) {
        return spans.stream()
                .anyMatch(span ->
                        span.style().equals("code-token-" + role)
                                && original.substring(span.start(), span.end()).equals(token));
    }

    private static void assertOrderedRanges(String original, List<CodeMarkup.Span> spans) {
        int prior = 0;
        for (var span : spans) {
            assertTrue(
                    span.start() >= prior
                            && span.end() > span.start()
                            && span.end() <= original.length());
            assertFalse(Character.isLowSurrogate(original.charAt(span.start())));
            if (span.end() < original.length()) {
                assertFalse(Character.isLowSurrogate(original.charAt(span.end())));
            }
            prior = span.end();
        }
    }
}
