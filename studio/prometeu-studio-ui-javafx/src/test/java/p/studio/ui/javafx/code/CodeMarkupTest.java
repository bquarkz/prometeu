package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.Position;
import p.studio.api.session.StyledSpan;
import p.studio.api.session.TokenStyle;
import p.studio.api.session.ViewPresentation;

class CodeMarkupTest {
    @Test
    void sourcePreparationPreservesCustomLanguageAndPrefersItsPresentationForJsonPath() {
        var text = "{\"x\":1}";
        var source =
                new ProjectSourceReader.Snapshot(
                        "custom",
                        "data.json",
                        ProjectSourceReader.Origin.PROJECT,
                        "custom-json",
                        text,
                        new ProjectSourceReader.Format(
                                false,
                                ProjectSourceReader.LineEndings.NONE,
                                false,
                                "hash",
                                text.length()));
        var presentation =
                new ViewPresentation(
                        List.of(
                                new StyledSpan(
                                        new Position(0, 0),
                                        new Position(0, 1),
                                        new TokenStyle("#56d4dd", false, false, false))),
                        List.of(),
                        false);
        var prepared = CodeWorkspace.prepareSource(source, Optional.of(presentation));
        var fallback = CodeWorkspace.prepareSource(source, Optional.empty());

        assertEquals("custom-json", prepared.languageId());
        assertEquals("custom-json", fallback.languageId());
        assertEquals(1, prepared.paint.highlights().size());
        assertTrue(prepared.markup.isEmpty());
        assertTrue(match(text, fallback.markup, "\"x\"", "property"));
    }

    @Test
    void colorsEscapesAndStartsFreshOnTheNextNdjsonLine() {
        var source =
                "{\"😀\": \"an \\\"escaped\\\" value\", \"n\": -12e+3}\n"
                        + "{\"bad\": \"unterminated\n{\"next\": false}\n";
        var language = CodeMarkup.language("events.NDJSON");
        assertNotNull(language);
        var spans = CodeMarkup.scan(source, language);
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
        var language = CodeMarkup.language("notes.MD");
        assertNotNull(language);
        var spans = CodeMarkup.scan(text, language);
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
