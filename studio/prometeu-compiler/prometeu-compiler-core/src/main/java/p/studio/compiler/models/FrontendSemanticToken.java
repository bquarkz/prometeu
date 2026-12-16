package p.studio.compiler.models;

import java.util.Objects;

public record FrontendSemanticToken(
        int startOffset,
        int endOffset,
        String semanticKey) {

    public FrontendSemanticToken {
        if (startOffset < 0) {
            throw new IllegalArgumentException("startOffset must be >= 0");
        }
        if (endOffset < startOffset) {
            throw new IllegalArgumentException("endOffset must be >= startOffset");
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
