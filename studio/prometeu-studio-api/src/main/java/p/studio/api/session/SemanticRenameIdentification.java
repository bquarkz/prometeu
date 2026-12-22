package p.studio.api.session;

import java.util.List;
import java.util.Objects;

public record SemanticRenameIdentification(
        SemanticRenameStatus status,
        String message,
        List<SemanticRenameCandidate> candidates,
        int occurrenceStart,
        int occurrenceEnd) {
    public SemanticRenameIdentification(
            SemanticRenameStatus status, String message, List<SemanticRenameCandidate> candidates) {
        this(status, message, candidates, -1, -1);
    }

    public SemanticRenameIdentification {
        Objects.requireNonNull(status);
        candidates = List.copyOf(candidates);
    }
}
