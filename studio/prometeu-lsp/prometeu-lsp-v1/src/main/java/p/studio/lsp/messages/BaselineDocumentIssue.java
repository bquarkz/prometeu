package p.studio.lsp.messages;

import java.util.Map;
import java.util.Objects;
import p.studio.utilities.json.ImmutableJson;

public record BaselineDocumentIssue(
        int startLine,
        int startCharacter,
        int endLine,
        int endCharacter,
        BaselineIssueSeverity severity,
        String source,
        String message,
        String code,
        Map<String, Object> data) {
    public BaselineDocumentIssue(
            int startLine,
            int startCharacter,
            int endLine,
            int endCharacter,
            BaselineIssueSeverity severity,
            String source,
            String message,
            String code) {
        this(
                startLine,
                startCharacter,
                endLine,
                endCharacter,
                severity,
                source,
                message,
                code,
                Map.of());
    }

    public BaselineDocumentIssue {
        severity = Objects.requireNonNull(severity, "severity");
        source = requireText(source, "source");
        message = requireText(message, "message");
        code = code == null ? "" : code.trim();
        data = ImmutableJson.object(data);
    }

    private static String requireText(final String value, final String field) {
        final String candidate = Objects.requireNonNull(value, field).trim();
        if (candidate.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return candidate;
    }
}
