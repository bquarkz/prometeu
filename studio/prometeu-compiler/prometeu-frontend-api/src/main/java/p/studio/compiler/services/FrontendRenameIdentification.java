package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

public record FrontendRenameIdentification(
        FrontendRenameStatus status,
        List<FrontendDeclarationTarget> candidates,
        int occurrenceStart,
        int occurrenceEnd) {
    public FrontendRenameIdentification(
            FrontendRenameStatus status, List<FrontendDeclarationTarget> candidates) {
        this(status, candidates, -1, -1);
    }

    public FrontendRenameIdentification {
        Objects.requireNonNull(status);
        candidates = List.copyOf(candidates);
    }
}
