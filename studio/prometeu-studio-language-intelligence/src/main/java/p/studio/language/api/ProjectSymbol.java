package p.studio.language.api;

import java.util.Objects;

public record ProjectSymbol(
        String name,
        String kind,
        String detail,
        String containerName,
        DeclarationTarget target,
        SymbolPresentation presentation) {
    public ProjectSymbol(
            String name,
            String kind,
            String detail,
            String containerName,
            DeclarationTarget target) {
        this(name, kind, detail, containerName, target, SymbolPresentation.DEFAULT);
    }

    public ProjectSymbol {
        Objects.requireNonNull(presentation);
        Objects.requireNonNull(name);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(detail);
        Objects.requireNonNull(containerName);
        Objects.requireNonNull(target);
    }
}
