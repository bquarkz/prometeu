package p.studio.language.api;

import java.util.List;

public record HoverResult(List<HoverCandidate> candidates, boolean complete, boolean available) {
    public HoverResult {
        candidates = List.copyOf(candidates);
    }
}
