package p.studio.language.api;

import java.util.Objects;

public record ProjectSymbol(
        String name, String kind, String detail, String containerName, DeclarationTarget target) {
    public ProjectSymbol {
        Objects.requireNonNull(name);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(detail);
        Objects.requireNonNull(containerName);
        Objects.requireNonNull(target);
    }
}
