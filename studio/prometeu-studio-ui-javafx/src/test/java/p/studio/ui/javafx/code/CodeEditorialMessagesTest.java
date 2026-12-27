package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import p.studio.api.session.Severity;
import p.studio.api.session.ViewDiagnostic;
import p.studio.language.api.Diagnostic;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.LexicalLanguage;
import p.studio.language.api.QuickFix;

class CodeEditorialMessagesTest {
    @Test
    void usesTheDiagnosticLanguageAndCurrentLocaleWithLiteralParameters() {
        var catalog =
                new LanguageCatalog(
                        List.of(
                                new LanguageProvider() {
                                    @Override
                                    public String id() {
                                        return "alternate";
                                    }

                                    @Override
                                    public Optional<LexicalLanguage> lexical() {
                                        return Optional.empty();
                                    }

                                    @Override
                                    public Optional<String> editorialMessage(
                                            Locale locale, String key) {
                                        if (!key.equals("unused")) return Optional.empty();
                                        return Optional.of(
                                                locale.equals(Locale.ENGLISH)
                                                        ? "Unused '{name}'"
                                                        : "Inútil '{name}'");
                                    }
                                }));
        String name = "$foo\\bar";
        var issue = diagnostic("alternate", Map.of("name", name));
        assertEquals(
                "Unused '" + name + "'",
                CodeEditorialMessages.diagnostic(catalog, Locale.ENGLISH, issue));
        assertEquals(
                "Inútil '" + name + "'",
                CodeEditorialMessages.diagnostic(catalog, Locale.of("pt", "BR"), issue));
        assertEquals(
                "original",
                CodeEditorialMessages.diagnostic(
                        catalog, Locale.ENGLISH, diagnostic("alternate", Map.of())));
        assertEquals(
                "original",
                CodeEditorialMessages.diagnostic(
                        catalog, Locale.ENGLISH, diagnostic("unknown", Map.of("name", name))));
    }

    @Test
    void fallsBackToOriginalDiagnosticAndActionTextWhenProviderFails() {
        var catalog =
                new LanguageCatalog(
                        List.of(
                                new LanguageProvider() {
                                    @Override
                                    public String id() {
                                        return "alternate";
                                    }

                                    @Override
                                    public Optional<LexicalLanguage> lexical() {
                                        return Optional.empty();
                                    }

                                    @Override
                                    public Optional<String> editorialMessage(
                                            Locale locale, String key) {
                                        throw new MissingResourceException(
                                                "Unavailable", "alternate", key);
                                    }
                                }));
        var issue = diagnostic("alternate", Map.of());
        var metadata =
                new Diagnostic(
                        Optional.empty(),
                        "WARNING",
                        "code",
                        "parse",
                        "unused",
                        Map.of(),
                        "original",
                        Path.of("source.alt"),
                        "PROJECT",
                        "issue",
                        List.of());
        var fix = new QuickFix(metadata, "Original action", 0, 0, "edit", "fix");
        assertEquals(
                issue.message(), CodeEditorialMessages.diagnostic(catalog, Locale.ENGLISH, issue));
        assertEquals(
                fix.title(),
                CodeEditorialMessages.quickFixTitle(catalog, "alternate", Locale.ENGLISH, fix));
    }

    private static ViewDiagnostic diagnostic(String language, Map<String, String> parameters) {
        return new ViewDiagnostic(
                null, null, Severity.WARNING, "code", "original", language, "unused", parameters);
    }
}
