package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineCompletion(
        boolean incomplete,
        List<BaselineCompletionItem> items) {
    public BaselineCompletion {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
    }
}
