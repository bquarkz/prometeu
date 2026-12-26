package p.studio.compiler.services;

import java.util.Set;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FrontendCompletionProvider {
    /** Language-specific characters that can request automatic completion. */
    default Set<String> triggerCharacters() {
        return Set.of();
    }

    FrontendCompletionResult complete(FrontendCompletionRequest request, BooleanSupplier cancelled);
}
