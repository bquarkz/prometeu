package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record RenameAnalysis(RenameStatus status, List<String> conflicts, List<RenameEdit> edits) {
    public RenameAnalysis {
        Objects.requireNonNull(status);
        conflicts = List.copyOf(conflicts);
        edits = List.copyOf(edits);
        if (status != RenameStatus.COMPLETE && !edits.isEmpty())
            throw new IllegalArgumentException("non-complete analysis cannot propose edits");
    }
}
