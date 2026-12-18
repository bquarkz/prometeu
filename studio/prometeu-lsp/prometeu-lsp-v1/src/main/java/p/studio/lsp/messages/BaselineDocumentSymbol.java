package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineDocumentSymbol(
        String name,
        BaselineDocumentSymbolKind kind,
        String detail,
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter,
        int selectionStartLine,
        int selectionStartCharacter,
        int selectionEndLine,
        int selectionEndCharacter,
        List<BaselineDocumentSymbol> children) {

    public BaselineDocumentSymbol {
        name = requireText(name, "name");
        kind = Objects.requireNonNull(kind, "kind");
        detail = detail == null ? "" : detail;
        if (startLine < 0
                || startCharacter < 0
                || endLine < 0
                || endCharacter < 0
                || selectionStartLine < 0
                || selectionStartCharacter < 0
                || selectionEndLine < 0
                || selectionEndCharacter < 0) {
            throw new IllegalArgumentException(
                    "document symbol range coordinates must not be negative");
        }
        children = children == null ? List.of() : List.copyOf(children);
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
