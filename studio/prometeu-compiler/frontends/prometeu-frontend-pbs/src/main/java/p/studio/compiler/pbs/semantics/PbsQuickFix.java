package p.studio.compiler.pbs.semantics;

import java.util.Objects;

public record PbsQuickFix(
        String diagnosticCode,
        int startOffset,
        int endOffset,
        String newText,
        String title) {

    public PbsQuickFix {
        diagnosticCode = requireText(diagnosticCode, "diagnosticCode");
        title = requireText(title, "title");
        if (startOffset < 0) {
            throw new IllegalArgumentException("startOffset must not be negative");
        }
        if (endOffset < startOffset) {
            throw new IllegalArgumentException("endOffset must not be before startOffset");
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
