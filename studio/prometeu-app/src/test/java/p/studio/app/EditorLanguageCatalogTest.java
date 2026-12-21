package p.studio.app;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.models.FrontendSpec;
import p.studio.compiler.services.FrontendPhaseService;
import p.studio.compiler.services.FrontendProvider;

final class EditorLanguageCatalogTest {
    @Test
    void discoversInstalledFrontendScanners() {
        var catalog = new StudioApplicationConfiguration().editorLanguageCatalog();
        assertTrue(catalog.find("pbs").orElseThrow().lexical().isPresent());
        assertTrue(catalog.find("unregistered-language").isEmpty());
    }

    @Test
    void retainsRegisteredFrontendWithoutLexicalCapability() {
        var id = "catalog-no-lexical-fixture";
        FrontendRegistryService.register(
                new FrontendProvider() {
                    public FrontendSpec specification() {
                        return FrontendSpec.builder().languageId(id).build();
                    }

                    public FrontendPhaseService compiler() {
                        throw new AssertionError("Catalog discovery must not compile");
                    }
                });
        try {
            var catalog = new StudioApplicationConfiguration().editorLanguageCatalog();
            assertTrue(catalog.find(id).isPresent());
            assertTrue(catalog.find(id).orElseThrow().lexical().isEmpty());
            assertTrue(catalog.find("unregistered-language").isEmpty());
        } finally {
            FrontendRegistryService.unregister(id);
        }
    }
}
