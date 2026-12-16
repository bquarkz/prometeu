package p.studio.lsp.messages;

import java.util.Objects;

public record BaselineRenameEdit(
        String uri,
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter,
        String newText) {

    public BaselineRenameEdit {
        uri = requireText(uri, "uri");
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException("rename range coordinates must not be negative");
        }
        newText = Objects.requireNonNull(newText, "newText");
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
