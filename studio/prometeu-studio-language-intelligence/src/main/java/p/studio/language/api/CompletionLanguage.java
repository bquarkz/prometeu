package p.studio.language.api;

import java.util.Set;
import java.util.function.BooleanSupplier;

@FunctionalInterface
public interface CompletionLanguage {
    /** Called on the editor thread for one typed code point. Implementations must be cheap. */
    default boolean triggersAutomatically(int codePoint) {
        return triggerCharacters().contains(Character.toString(codePoint));
    }

    /** Explicit trigger characters, separate from any automatic typing policy. */
    default Set<String> triggerCharacters() {
        return Set.of();
    }

    CompletionResult complete(CompletionRequest request, BooleanSupplier cancelled);
}
