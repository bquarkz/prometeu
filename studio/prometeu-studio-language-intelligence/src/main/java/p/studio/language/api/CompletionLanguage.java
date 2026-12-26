package p.studio.language.api;

import java.util.Set;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface CompletionLanguage {
    /** Language-specific characters that can request automatic completion. */
    default Set<String> triggerCharacters() {
        return Set.of();
    }

    CompletionResult complete(CompletionRequest request, BooleanSupplier cancelled);
}
