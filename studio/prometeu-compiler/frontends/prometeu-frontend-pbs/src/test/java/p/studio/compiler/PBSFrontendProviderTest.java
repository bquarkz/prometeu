package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import p.studio.compiler.services.PBSFrontendPhaseService;

class PBSFrontendProviderTest {

    @Test
    void shouldExposePbsSpecificationAndCompiler() {
        final var provider = new PBSFrontendProvider();

        assertEquals(PBSDefinitions.PBS.getLanguageId(), provider.specification().getLanguageId());
        assertInstanceOf(PBSFrontendPhaseService.class, provider.compiler());
        assertTrue(provider.languageService().isPresent());
        assertInstanceOf(
                PBSFrontendLanguageService.class, provider.languageService().orElseThrow());
    }
}
