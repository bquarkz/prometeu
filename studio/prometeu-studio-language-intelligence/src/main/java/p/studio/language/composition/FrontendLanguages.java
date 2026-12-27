package p.studio.language.composition;

import java.util.Optional;
import p.studio.compiler.services.FrontendLexicalScanner;
import p.studio.compiler.services.FrontendProvider;
import p.studio.language.api.LanguageProvider;
import p.studio.language.internal.FrontendLanguageProvider;
import p.studio.language.spi.FrontendDiagnosticRunner;

/** Adapts a compiler frontend's editorial capabilities to the Studio language catalog. */
public final class FrontendLanguages {
    private FrontendLanguages() {}

    public static LanguageProvider provider(String id, FrontendLexicalScanner scanner) {
        return new FrontendLanguageProvider(id, scanner);
    }

    public static LanguageProvider provider(String id, Optional<FrontendLexicalScanner> scanner) {
        return new FrontendLanguageProvider(id, scanner);
    }

    public static LanguageProvider provider(
            FrontendProvider frontend, FrontendDiagnosticRunner runner) {
        return new FrontendLanguageProvider(frontend, runner);
    }
}
