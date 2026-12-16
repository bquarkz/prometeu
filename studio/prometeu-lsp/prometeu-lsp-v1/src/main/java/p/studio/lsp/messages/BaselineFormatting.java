package p.studio.lsp.messages;

import java.util.List;

public record BaselineFormatting(List<BaselineTextEdit> edits) {
    public BaselineFormatting {
        edits = edits == null ? List.of() : List.copyOf(edits);
    }

    public static BaselineFormatting empty() {
        return new BaselineFormatting(List.of());
    }
}
