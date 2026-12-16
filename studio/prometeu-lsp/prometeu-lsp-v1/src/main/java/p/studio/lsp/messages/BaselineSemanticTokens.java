package p.studio.lsp.messages;

import java.util.List;
import java.util.Objects;

public record BaselineSemanticTokens(
        List<String> legend,
        List<BaselineSemanticToken> tokens) {

    public BaselineSemanticTokens {
        legend = List.copyOf(Objects.requireNonNull(legend, "legend"));
        tokens = List.copyOf(Objects.requireNonNull(tokens, "tokens"));
    }
}
