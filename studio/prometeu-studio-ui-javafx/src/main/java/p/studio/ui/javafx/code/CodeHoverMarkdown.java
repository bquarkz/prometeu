package p.studio.ui.javafx.code;

import java.util.LinkedHashSet;
import p.studio.language.api.HoverResult;

/** Formats confirmed symbol information for both hover and Learn. */
final class CodeHoverMarkdown {
    private CodeHoverMarkdown() {}

    static String render(
            HoverResult response,
            String aliasLabel,
            String moduleLabel,
            String missingLabel,
            String unverifiedLabel) {
        var output = new StringBuilder();
        for (var candidate : response.candidates()) {
            if (!output.isEmpty()) output.append("\n\n---\n\n");
            if (!candidate.origin().isBlank())
                output.append("# ")
                        .append(moduleLabel)
                        .append(": ")
                        .append(candidate.origin())
                        .append("\n\n");
            var signatures = new LinkedHashSet<>(candidate.signatures());
            signatures.removeIf(String::isBlank);
            if (!signatures.isEmpty()) {
                for (var signature : signatures) {
                    if (!output.isEmpty() && !output.toString().endsWith("\n\n"))
                        output.append("\n\n");
                    output.append("## `").append(signature.replace("`", "\\`")).append("`");
                }
            } else {
                output.append("## `").append(candidate.name());
                if (!candidate.detail().isBlank()) output.append(" : ").append(candidate.detail());
                output.append("`");
            }
            if (!signatures.isEmpty()
                    && !candidate.detail().isBlank()
                    && !signatures.contains(candidate.detail())
                    && !candidate.detail().equals(candidate.name())) {
                output.append("\n\n").append(candidate.detail());
            }
            if (!candidate.originalName().isBlank())
                output.append("\n\n")
                        .append(aliasLabel)
                        .append(": `")
                        .append(candidate.originalName())
                        .append('`');
            String documentation = candidate.documentation();
            if (documentation.isBlank())
                documentation = response.complete() ? missingLabel : unverifiedLabel;
            output.append("\n\n").append(documentation);
        }
        return output.toString();
    }
}
