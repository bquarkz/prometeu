package p.studio.language.api;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** The optional origin identifies the full name range in the exact request revision. */
public record ReferenceResult(
        ReferenceStatus status,
        List<DeclarationTarget> declarations,
        List<ReferenceLocation> usages,
        Optional<ReferenceLocation> origin) {
    public ReferenceResult(
            ReferenceStatus status,
            List<DeclarationTarget> declarations,
            List<ReferenceLocation> usages) {
        this(status, declarations, usages, Optional.empty());
    }

    public ReferenceResult {
        Objects.requireNonNull(status);
        Objects.requireNonNull(origin);
        declarations = List.copyOf(declarations);
        usages = List.copyOf(usages);
    }
}
