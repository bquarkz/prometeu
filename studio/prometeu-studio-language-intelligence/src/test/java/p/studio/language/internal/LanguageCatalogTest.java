package p.studio.language.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.compiler.services.FrontendLexicalToken;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.LexicalLanguage;
import p.studio.language.composition.FrontendLanguages;

class LanguageCatalogTest {
    @Test
    void discoversIndependentLanguagesAndOptionalCapability() {
        FrontendLexicalScanner scanner =
                (text, offset, check, stop) -> {
                    var tokens = new ArrayList<FrontendLexicalToken>();
                    for (int i = offset; i < text.length(); i++) {
                        check.run();
                        var token = new FrontendLexicalToken(i, i + 1, "character");
                        tokens.add(token);
                        if (stop.test(token)) break;
                    }
                    return tokens;
                };
        var first = new FrontendLanguageProvider("one", scanner);
        var second = new FrontendLanguageProvider("two", scanner);
        LanguageProvider absent =
                new LanguageProvider() {
                    public String id() {
                        return "absent";
                    }

                    public Optional<LexicalLanguage> lexical() {
                        return Optional.empty();
                    }
                };
        var catalog = new LanguageCatalog(List.of(first, second, absent));
        var scannerless = FrontendLanguages.provider("scannerless", Optional.empty());
        var withScannerless = new LanguageCatalog(List.of(first, scannerless));
        assertFalse(withScannerless.find("unknown").isPresent());
        assertFalse(withScannerless.find("scannerless").orElseThrow().lexical().isPresent());
        assertFalse(catalog.find("unknown").isPresent());
        assertFalse(catalog.find("absent").orElseThrow().lexical().isPresent());
        assertEquals(
                "character",
                catalog.find("two")
                        .orElseThrow()
                        .lexical()
                        .orElseThrow()
                        .create()
                        .analyze("x", () -> {})
                        .getFirst()
                        .category());
        assertThrows(
                IllegalArgumentException.class, () -> new LanguageCatalog(List.of(first, first)));
    }

    @Test
    void scannerWithoutRestartGuaranteeRebuildsMultilineState() {
        var starts = new ArrayList<Integer>();
        FrontendLexicalScanner multiline =
                (text, offset, check, stop) -> {
                    starts.add(offset);
                    var tokens = new ArrayList<FrontendLexicalToken>();
                    int cursor = offset;
                    while (cursor < text.length()) {
                        check.run();
                        int start = cursor;
                        String category = "text";
                        if (text.startsWith("/*", cursor)) {
                            category = "comment";
                            int end = text.indexOf("*/", cursor + 2);
                            cursor = end < 0 ? text.length() : end + 2;
                        } else {
                            cursor++;
                        }
                        var token = new FrontendLexicalToken(start, cursor, category);
                        tokens.add(token);
                        if (stop.test(token)) break;
                    }
                    return tokens;
                };
        var provider = new FrontendLanguageProvider("multiline", multiline);
        var first = provider.lexical().orElseThrow().create();
        var second = provider.lexical().orElseThrow().create();
        first.analyze("a /* open\ninside", () -> {});
        second.analyze("other", () -> {});
        var edited = "a /* open\ninside */ z";
        var actual = first.update(edited, 16, 0, 5, () -> {});
        var expected = provider.lexical().orElseThrow().create().analyze(edited, () -> {});
        assertEquals(expected, actual);
        assertEquals(List.of(0, 0, 0, 0), starts);
        assertEquals(
                provider.lexical().orElseThrow().create().analyze("others", () -> {}),
                second.update("others", 5, 0, 1, () -> {}));
    }
}
