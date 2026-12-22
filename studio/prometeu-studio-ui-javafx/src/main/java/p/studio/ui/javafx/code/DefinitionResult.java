package p.studio.ui.javafx.code;

import java.util.*;

public record DefinitionResult(
        DefinitionStatus status, List<DefinitionTarget> targets, NavigationIntent intent) {
    public DefinitionResult {
        Objects.requireNonNull(status);
        Objects.requireNonNull(intent);
        targets = List.copyOf(targets);
        if ((status == DefinitionStatus.FOUND) != !targets.isEmpty()) {
            throw new IllegalArgumentException("Only a found result has targets");
        }
    }

    public DefinitionResult(DefinitionStatus status, List<DefinitionTarget> targets) {
        this(status, targets, NavigationIntent.DEFINITION);
    }

    public DefinitionResult(DefinitionStatus status) {
        this(status, List.of());
    }
}
