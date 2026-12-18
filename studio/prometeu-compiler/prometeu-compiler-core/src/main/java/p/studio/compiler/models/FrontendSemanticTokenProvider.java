package p.studio.compiler.models;

import java.util.List;

@FunctionalInterface
public interface FrontendSemanticTokenProvider {
    FrontendSemanticTokenProvider NOOP = documentText -> List.of();

    List<FrontendSemanticToken> tokenize(String documentText);

    /**
     * Optional first-paint tokens using only the supplied document. Return at most {@code limit}
     * tokens and propagate cancellation. Offsets are UTF-8 bytes.
     */
    default List<FrontendSemanticToken> initialTokens(
            String documentText, int limit, Runnable checkCancelled) {
        return List.of();
    }

    static FrontendSemanticTokenProvider noop() {
        return NOOP;
    }
}
