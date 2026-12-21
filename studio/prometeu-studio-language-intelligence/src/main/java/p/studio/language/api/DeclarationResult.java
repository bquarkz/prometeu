package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record DeclarationResult(DeclarationStatus status, List<DeclarationTarget> targets) {
    public DeclarationResult {
        Objects.requireNonNull(status);
        targets = List.copyOf(targets);
    }
}
