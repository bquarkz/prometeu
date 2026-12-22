package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record HoverCandidate(
        String name,
        String kind,
        String detail,
        String origin,
        List<String> signatures,
        String documentation,
        String originalName) {
    public HoverCandidate {
        Objects.requireNonNull(name);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(detail);
        Objects.requireNonNull(origin);
        signatures = List.copyOf(signatures);
        Objects.requireNonNull(documentation);
        Objects.requireNonNull(originalName);
    }
}
