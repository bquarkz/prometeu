package p.studio.language.api;

import java.util.Objects;

public record CompletionItem(
        String id, String label, String detail, CompletionEdit enter, CompletionEdit tab) {
    public CompletionItem {
        Objects.requireNonNull(id);
        Objects.requireNonNull(label);
        Objects.requireNonNull(detail);
        Objects.requireNonNull(enter);
        Objects.requireNonNull(tab);
    }
}
