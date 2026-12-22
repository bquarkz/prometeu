package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

public record FrontendCompletionResult(
        FrontendCompletionStatus status,
        int prefixStartUtf16,
        int prefixEndUtf16,
        List<FrontendCompletionItem> items) {
    public FrontendCompletionResult {
        Objects.requireNonNull(status);
        items = List.copyOf(items);
    }
}
