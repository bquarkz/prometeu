package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import p.studio.compiler.services.PbsFrontendPhaseService;

class PbsFrontendProviderTest {

    @Test
    void shouldExposePbsSpecificationAndCompiler() {
        final var provider = new PbsFrontendProvider();

        assertEquals(PbsDefinitions.PBS.getLanguageId(), provider.specification().getLanguageId());
        assertInstanceOf(PbsFrontendPhaseService.class, provider.compiler());
        assertTrue(provider.languageService().isPresent());
        assertInstanceOf(
                PbsFrontendLanguageService.class, provider.languageService().orElseThrow());
    }
}
