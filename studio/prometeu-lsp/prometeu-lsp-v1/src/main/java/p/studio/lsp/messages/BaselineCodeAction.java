package p.studio.lsp.messages;

import java.util.Objects;

public record BaselineCodeAction(
        String title,
        String diagnosticCode,
        String uri,
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter,
        String newText) {

    public BaselineCodeAction {
        title = requireText(title, "title");
        diagnosticCode = requireText(diagnosticCode, "diagnosticCode");
        uri = requireText(uri, "uri");
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException("code action range coordinates must not be negative");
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
