package p.studio.compiler.services;

import java.util.List;

public record FrontendHoverResult(
        List<FrontendHover> candidates, boolean complete, boolean available) {
    public FrontendHoverResult {
        candidates = List.copyOf(candidates);
    }
}
