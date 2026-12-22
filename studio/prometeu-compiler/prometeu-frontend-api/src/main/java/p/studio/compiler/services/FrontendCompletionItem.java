package p.studio.compiler.services;

import java.util.Objects;

public record FrontendCompletionItem(
        String id,
        String label,
        String detail,
        FrontendCompletionEdit enter,
        FrontendCompletionEdit tab) {
    public FrontendCompletionItem {
        Objects.requireNonNull(id);
        Objects.requireNonNull(label);
        Objects.requireNonNull(detail);
        Objects.requireNonNull(enter);
        Objects.requireNonNull(tab);
    }
}
