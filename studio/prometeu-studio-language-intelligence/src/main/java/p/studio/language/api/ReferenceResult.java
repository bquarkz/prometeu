package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record ReferenceResult(
        ReferenceStatus status,
        List<DeclarationTarget> declarations,
        List<ReferenceLocation> usages) {
    public ReferenceResult {
        Objects.requireNonNull(status);
        declarations = List.copyOf(declarations);
        usages = List.copyOf(usages);
    }
}
