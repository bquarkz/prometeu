package p.studio.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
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
    void exposesPbsInteractiveIndentationForTheCapturedText() {
        var indentation =
                new StudioApplicationConfiguration()
                        .editorLanguageCatalog()
                        .find("pbs")
                        .orElseThrow()
                        .indentation()
                        .orElseThrow();
        String text = "fn f() {\n    let label = \"😀 {\"; // {";
        var snapshot = indentation.prepare(text, () -> false);

        assertEquals(1, snapshot.afterOpening(text.indexOf('{') + 1).orElseThrow());
        assertTrue(snapshot.afterOpening(text.indexOf('{', text.indexOf("😀")) + 1).isEmpty());
        assertTrue(snapshot.afterOpening(text.length()).isEmpty());
        assertTrue(snapshot.afterInsertingOpening(text.length(), "{").isEmpty());
        assertThrows(CancellationException.class, () -> indentation.prepare(text, () -> true));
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
            assertTrue(catalog.find(id).orElseThrow().indentation().isEmpty());
            assertTrue(catalog.find("unregistered-language").isEmpty());
        } finally {
            FrontendRegistryService.unregister(id);
        }
    }
}
