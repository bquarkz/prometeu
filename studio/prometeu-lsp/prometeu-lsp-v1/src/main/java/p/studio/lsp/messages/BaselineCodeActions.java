package p.studio.lsp.messages;

import java.util.List;

public record BaselineCodeActions(List<BaselineCodeAction> actions) {
    public BaselineCodeActions {
        actions = actions == null ? List.of() : List.copyOf(actions);
    }

    public static BaselineCodeActions empty() {
        return new BaselineCodeActions(List.of());
    }
}
