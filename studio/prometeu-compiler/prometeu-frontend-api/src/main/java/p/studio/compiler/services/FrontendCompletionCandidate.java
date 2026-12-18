package p.studio.compiler.services;

import java.util.Objects;
import java.util.Optional;

public record FrontendCompletionCandidate(
        String label,
        FrontendSymbolKind kind,
        String detail,
        String documentation,
        String origin,
        Optional<Replacement> replacement) {

    /** A single plain-text replacement in the frontend's UTF-8 byte coordinates. */
    public record Replacement(int startOffset, int endOffset, String text) {
        public Replacement {
            if (startOffset < 0 || endOffset < startOffset) {
                throw new IllegalArgumentException("Invalid completion range");
            }
            Objects.requireNonNull(text, "text");
        }
    }

    public FrontendCompletionCandidate(
            String label,
            FrontendSymbolKind kind,
            String detail,
            String documentation,
            String origin) {
        this(label, kind, detail, documentation, origin, Optional.empty());
    }

    public FrontendCompletionCandidate {
        label = requireText(label, "label");
        kind = Objects.requireNonNull(kind, "kind");
        detail = normalize(detail);
        documentation = normalize(documentation);
        origin = normalize(origin);
        Objects.requireNonNull(replacement, "replacement");
    }

    private static String normalize(final String value) {
        return value == null ? "" : value.trim();
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
