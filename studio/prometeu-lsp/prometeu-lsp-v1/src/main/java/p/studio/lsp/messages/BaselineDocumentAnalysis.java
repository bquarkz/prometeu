package p.studio.lsp.messages;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.studio.utilities.json.ImmutableJson;

public record BaselineDocumentAnalysis(
        List<BaselineDocumentIssue> issues, Map<String, Object> details) {
    public BaselineDocumentAnalysis(List<BaselineDocumentIssue> issues) {
        this(issues, Map.of());
    }

    public BaselineDocumentAnalysis {
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        details = ImmutableJson.object(details);
    }
}
