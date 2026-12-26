package p.studio.language.api;

import java.util.function.BooleanSupplier;

public interface DocumentLinksLanguage {
    DocumentLinksResult resolve(HighlightSnapshot snapshot, BooleanSupplier cancelled);
}
