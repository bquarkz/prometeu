package p.studio.language.api;

import java.util.function.BooleanSupplier;

public interface CompletionLanguage {
    CompletionResult complete(CompletionRequest request, BooleanSupplier cancelled);
}
