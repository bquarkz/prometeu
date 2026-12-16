package p.studio.lsp.messages;

import java.util.Objects;
import java.util.Optional;

public record BaselineCompletionItem(
        String label,
        BaselineCompletionItemKind kind,
        String detail,
        String documentation,
        Optional<BaselineTextEdit> textEdit) {
    public BaselineCompletionItem(String label, BaselineCompletionItemKind kind, String detail,
            String documentation) {
        this(label, kind, detail, documentation, Optional.empty());
    }

    public BaselineCompletionItem {
        label = requireText(label, "label");
        kind = Objects.requireNonNull(kind, "kind");
        detail = normalize(detail);
        documentation = normalize(documentation);
        Objects.requireNonNull(textEdit, "textEdit");
    }

    private static String requireText(
            final String value,
            final String field) {
        final String candidate = normalize(value);
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }

    private static String normalize(final String value) {
        return value == null ? "" : value.trim();
    }
}
