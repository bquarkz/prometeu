package p.studio.compiler.models;

import java.util.Objects;

public record FrontendTokenStyleSpec(
        String semanticKey,
        String foreground,
        boolean italic,
        boolean bold,
        boolean underline) {

    public FrontendTokenStyleSpec {
        semanticKey = requireText(semanticKey, "semanticKey");
        foreground = requireText(foreground, "foreground");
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
