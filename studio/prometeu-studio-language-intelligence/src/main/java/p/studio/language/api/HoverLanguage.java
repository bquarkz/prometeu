package p.studio.language.api;

import java.util.Locale;
import java.util.function.BooleanSupplier;

public interface HoverLanguage {
    HoverResult resolve(DeclarationSnapshot snapshot, BooleanSupplier cancelled);

    default HoverResult resolve(
            DeclarationSnapshot snapshot,
            SignatureHelpDocumentationContext documentation,
            Locale locale,
            BooleanSupplier cancelled) {
        return resolve(snapshot, cancelled);
    }
}
