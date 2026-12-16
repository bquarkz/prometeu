package p.studio.lsp.messages;

import java.util.Objects;

public record BaselineSemanticToken(
        int line,
        int startCharacter,
        int length,
        String semanticKey) {

    public BaselineSemanticToken {
        if (line < 0) {
            throw new IllegalArgumentException("line must be >= 0");
        }
        if (startCharacter < 0) {
            throw new IllegalArgumentException("startCharacter must be >= 0");
        }
        if (length <= 0) {
            throw new IllegalArgumentException("length must be > 0");
        }
        semanticKey = requireText(semanticKey, "semanticKey");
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
