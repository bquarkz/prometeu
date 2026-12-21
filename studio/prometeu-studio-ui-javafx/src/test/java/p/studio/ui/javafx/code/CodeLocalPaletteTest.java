package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.language.api.HighlightStyle;
import p.studio.language.api.LexicalSegment;

class CodeLocalPaletteTest {
    @Test
    void lexicalKeysUseProviderClassesAndUnknownKeysFallBackToCategories() {
        var styles = new CodeTokenStyles(List.of(), "");
        var spans =
                CodeLanguagePresentation.localSpans(
                        List.of(
                                new LexicalSegment(0, 3, "keyword", "special"),
                                new LexicalSegment(3, 4, "number", "unknown"),
                                new LexicalSegment(4, 5, "plain")),
                        styles,
                        Map.of("special", new HighlightStyle("#123456", false, false, false)));
        assertEquals(styles.register("special", null), spans.getFirst().style());
        assertEquals("code-token-number", spans.get(1).style());
        assertEquals(2, spans.size());
    }

    @Test
    void providerWithoutThemeUsesGenericClasses() {
        var spans =
                CodeLanguagePresentation.localSpans(
                        List.of(new LexicalSegment(0, 3, "keyword", "special")),
                        new CodeTokenStyles(List.of(), ""),
                        Map.of());
        assertEquals("code-token-keyword", spans.getFirst().style());
    }
}
