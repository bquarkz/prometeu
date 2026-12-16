package p.studio.compiler.services;

import java.nio.file.Path;
import java.util.Objects;

public record FrontendCodeAction(
        String title,
        String diagnosticCode,
        Path path,
        int startOffset,
        int endOffset,
        String newText) {

    public FrontendCodeAction {
        title = requireText(title, "title");
        diagnosticCode = requireText(diagnosticCode, "diagnosticCode");
        path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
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
