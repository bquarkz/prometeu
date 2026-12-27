package p.studio.language.api;

import java.util.List;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface QuickFixLanguage {
    /** Diagnoses and edits share the captured source's UTF-16 coordinate space. */
    QuickFixResult resolve(
            HighlightSource source, List<Diagnostic> diagnostics, BooleanSupplier cancelled);
}
