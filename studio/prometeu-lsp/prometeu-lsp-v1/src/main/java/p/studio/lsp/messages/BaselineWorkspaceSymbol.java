package p.studio.lsp.messages;

import java.util.Objects;

public record BaselineWorkspaceSymbol(
        String name,
        BaselineDocumentSymbolKind kind,
        String detail,
        String containerName,
        String uri,
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter) {

    public BaselineWorkspaceSymbol {
        name = requireText(name, "name");
        kind = Objects.requireNonNull(kind, "kind");
        detail = detail == null ? "" : detail;
        containerName = containerName == null ? "" : containerName;
        uri = requireText(uri, "uri");
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException("workspace symbol range coordinates must not be negative");
        }
    }

    private static String requireText(
            final String value,
            final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
