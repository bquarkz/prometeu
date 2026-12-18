package p.studio.app.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import p.studio.compiler.FrontendRegistryService;

class CompilerProjectLanguageCatalogTest {
    @Test
    void listsLanguagesFromRegisteredProviders() {
        FrontendRegistryService.bootstrapDefaults();

        final var templates = new CompilerProjectLanguageCatalog().listLanguageTemplates();

        assertEquals(1, templates.size());
        assertEquals("pbs", templates.getFirst().languageId());
    }
}
