package p.studio.compiler.services;

import java.util.function.BooleanSupplier;

public interface FrontendCompletionProvider {
    FrontendCompletionResult complete(FrontendCompletionRequest request, BooleanSupplier cancelled);
}
