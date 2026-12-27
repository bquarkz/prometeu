package p.studio.compiler.services;

import java.util.Set;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface FrontendCompletionProvider {
    /** Called on the editor thread for one typed code point. Implementations must be cheap. */
    default boolean triggersAutomatically(int codePoint) {
        return triggerCharacters().contains(Character.toString(codePoint));
    }

    /** Explicit trigger characters, separate from any automatic typing policy. */
    default Set<String> triggerCharacters() {
        return Set.of();
    }

    FrontendCompletionResult complete(FrontendCompletionRequest request, BooleanSupplier cancelled);
}
