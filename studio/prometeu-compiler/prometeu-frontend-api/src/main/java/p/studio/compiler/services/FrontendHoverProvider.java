package p.studio.compiler.services;

import java.util.Locale;
import java.util.function.BooleanSupplier;

public interface FrontendHoverProvider {
    FrontendHoverResult hover(FrontendDeclarationSnapshot snapshot, BooleanSupplier cancelled);

    default FrontendHoverResult hover(
            FrontendDeclarationSnapshot snapshot,
            FrontendDocumentationContext documentation,
            Locale locale,
            BooleanSupplier cancelled) {
        return hover(snapshot, cancelled);
    }
}
