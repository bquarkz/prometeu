package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import p.studio.api.session.ProjectDocuments;
import p.studio.language.api.LanguageCatalog;
import p.studio.language.api.LanguageProvider;
import p.studio.language.api.LexicalLanguage;

final class CodeLocalLanguageTest {
    @Test
    void unnamedDraftSelectsDocumentLanguageAndMissingProvidersAreSafe() {
        var draft =
                new ProjectDocuments.Document(
                        "draft", null, "pbs", UUID.randomUUID(), 0, "", false, true);
        assertEquals("pbs", CodeLanguagePresentation.languageId(draft, null));
        assertTrue(CodeLanguagePresentation.usesLocalHighlight(draft));
        assertTrue(CodeLanguagePresentation.usesLocalHighlight(null));
        var bound =
                new ProjectDocuments.Document(
                        "main", "src/main.pbs", "pbs", UUID.randomUUID(), 0, "", false, true);
        assertFalse(CodeLanguagePresentation.usesLocalHighlight(bound));
        var empty = new LanguageCatalog(List.of());
        assertFalse(CodeLanguagePresentation.hasLocalLanguage(empty, "pbs"));
        assertFalse(CodeLanguagePresentation.hasLocalLanguage(empty, null));
        LanguageProvider withoutLexer =
                new LanguageProvider() {
                    public String id() {
                        return "pbs";
                    }

                    public Optional<LexicalLanguage> lexical() {
                        return Optional.empty();
                    }
                };
        assertFalse(
                CodeLanguagePresentation.hasLocalLanguage(
                        new LanguageCatalog(List.of(withoutLexer)), "pbs"));
    }
}
