package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record CompletionResult(
        CompletionStatus status,
        int prefixStartUtf16,
        int prefixEndUtf16,
        List<CompletionItem> items) {
    public CompletionResult {
        Objects.requireNonNull(status);
        items = List.copyOf(items);
    }
}
