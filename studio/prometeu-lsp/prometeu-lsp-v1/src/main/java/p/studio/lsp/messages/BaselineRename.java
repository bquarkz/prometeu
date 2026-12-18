package p.studio.lsp.messages;

import java.util.List;

public record BaselineRename(boolean applied, String message, List<BaselineRenameEdit> edits) {

    public BaselineRename {
        message = message == null ? "" : message;
        edits = edits == null ? List.of() : List.copyOf(edits);
    }

    public static BaselineRename unsupported() {
        return new BaselineRename(false, "unsupported", List.of());
    }

    public static BaselineRename refused(final String message) {
        return new BaselineRename(
                false,
                message == null || message.isBlank() ? "not renameable" : message,
                List.of());
    }

    public static BaselineRename applied(final List<BaselineRenameEdit> edits) {
        return new BaselineRename(true, "", edits);
    }
}
