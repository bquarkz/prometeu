package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineDocumentAnalysis(
        List<BaselineDocumentIssue> issues,
        java.util.Map<String, Object> details) {
    public BaselineDocumentAnalysis(List<BaselineDocumentIssue> issues) { this(issues, java.util.Map.of()); }

    public BaselineDocumentAnalysis {
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        details = p.studio.utilities.json.ImmutableJson.object(details);
    }
}
