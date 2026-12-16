package p.studio.lsp.messages;

import java.util.Objects;

public record BaselineDocumentLink(
        String targetUri,
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter) {

    public BaselineDocumentLink {
        targetUri = requireText(targetUri, "targetUri");
        if (startLine < 0 || startCharacter < 0 || endLine < 0 || endCharacter < 0) {
            throw new IllegalArgumentException("document link range coordinates must not be negative");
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
