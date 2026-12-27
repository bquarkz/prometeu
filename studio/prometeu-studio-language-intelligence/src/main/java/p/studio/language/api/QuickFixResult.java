package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record QuickFixResult(Status status, List<QuickFix> fixes) {
    public enum Status {
        COMPLETE,
        UNAVAILABLE,
        FAILED
    }

    public QuickFixResult {
        Objects.requireNonNull(status);
        fixes = List.copyOf(fixes);
    }
}
