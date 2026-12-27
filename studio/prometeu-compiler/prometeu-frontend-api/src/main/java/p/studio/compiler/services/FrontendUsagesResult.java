package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** The optional origin identifies the full name range in the exact request revision. */
public record FrontendUsagesResult(
        FrontendUsagesStatus status,
        List<FrontendDeclarationTarget> declarations,
        List<FrontendUsageLocation> usages,
        Optional<FrontendUsageLocation> origin) {
    public FrontendUsagesResult(
            FrontendUsagesStatus status,
            List<FrontendDeclarationTarget> declarations,
            List<FrontendUsageLocation> usages) {
        this(status, declarations, usages, Optional.empty());
    }

    public FrontendUsagesResult {
        Objects.requireNonNull(status);
        Objects.requireNonNull(origin);
        declarations = List.copyOf(declarations);
        usages = List.copyOf(usages);
    }
}
