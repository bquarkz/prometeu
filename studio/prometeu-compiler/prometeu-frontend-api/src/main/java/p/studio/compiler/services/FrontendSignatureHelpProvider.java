package p.studio.compiler.services;

import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

public interface FrontendSignatureHelpProvider {
    Set<String> triggerCharacters();

    Set<String> retriggerCharacters();

    FrontendSignatureHelpResult resolve(
            FrontendDeclarationSnapshot snapshot,
            FrontendSignatureHelpReason reason,
            BooleanSupplier cancelled);

    default FrontendSignatureHelpResult resolveDocumentation(
            FrontendSignatureHelpResult result,
            FrontendDocumentationContext context,
            Locale locale,
            BooleanSupplier cancelled) {
        return result;
    }
}
