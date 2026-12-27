package p.studio.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;
import org.junit.jupiter.api.Test;
import p.studio.compiler.services.PbsFrontendPhaseService;

class PbsFrontendProviderTest {
    @Test
    void suppliesLocalizedEditorialMessagesWithoutJvmLocaleFallback() {
        var provider = new PbsFrontendProvider();
        assertEquals(
                "The return value of '{callee}' is unused",
                provider.editorialMessage(Locale.ENGLISH, "pbs.ignored-value.call").orElseThrow());
        assertEquals(
                "O valor de retorno de '{callee}' não é utilizado",
                provider.editorialMessage(Locale.of("pt", "BR"), "pbs.ignored-value.call")
                        .orElseThrow());
        assertTrue(
                provider.editorialMessage(Locale.of("pt", "BR"), "quickFix.insertSemicolon")
                        .isPresent());
        assertTrue(provider.editorialMessage(Locale.GERMAN, "pbs.ignored-value.call").isEmpty());
    }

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
