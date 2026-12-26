package p.studio.language.api;

import java.util.Locale;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Optional language-owned signature help and its automatic trigger characters. */
public interface SignatureHelpLanguage {
    Set<String> triggerCharacters();

    Set<String> retriggerCharacters();

    SignatureHelpResult resolve(
            DeclarationSnapshot snapshot, SignatureHelpReason reason, BooleanSupplier cancelled);

    default SignatureHelpResult resolveDocumentation(
            SignatureHelpResult result,
            SignatureHelpDocumentationContext context,
            Locale locale,
            BooleanSupplier cancelled) {
        return result;
    }
}
