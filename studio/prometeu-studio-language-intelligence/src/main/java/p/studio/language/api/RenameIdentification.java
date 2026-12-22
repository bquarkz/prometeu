package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record RenameIdentification(
        RenameStatus status,
        List<DeclarationTarget> candidates,
        int occurrenceStart,
        int occurrenceEnd) {
    public RenameIdentification(RenameStatus status, List<DeclarationTarget> candidates) {
        this(status, candidates, -1, -1);
    }

    public RenameIdentification {
        Objects.requireNonNull(status);
        candidates = List.copyOf(candidates);
    }
}
