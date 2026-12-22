package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

public record FrontendUsagesResult(
        FrontendUsagesStatus status,
        List<FrontendDeclarationTarget> declarations,
        List<FrontendUsageLocation> usages) {
    public FrontendUsagesResult {
        Objects.requireNonNull(status);
        declarations = List.copyOf(declarations);
        usages = List.copyOf(usages);
    }
}
