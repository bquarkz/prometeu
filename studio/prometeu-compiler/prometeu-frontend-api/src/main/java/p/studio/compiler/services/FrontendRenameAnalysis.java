package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

public record FrontendRenameAnalysis(
        FrontendRenameStatus status,
        List<String> conflicts,
        List<FrontendCapturedRenameEdit> edits) {
    public FrontendRenameAnalysis {
        Objects.requireNonNull(status);
        conflicts = List.copyOf(conflicts);
        edits = List.copyOf(edits);
        if (status != FrontendRenameStatus.COMPLETE && !edits.isEmpty())
            throw new IllegalArgumentException("non-complete analysis cannot propose edits");
    }
}
