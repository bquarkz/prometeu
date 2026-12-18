package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

public record FrontendRenameResult(Status status, String message, List<FrontendRenameEdit> edits) {

    public enum Status {
        UNSUPPORTED,
        REFUSED,
        APPLIED
    }

    public FrontendRenameResult {
        status = Objects.requireNonNull(status, "status");
        message = message == null ? "" : message.trim();
        edits = edits == null ? List.of() : List.copyOf(edits);
        if (status == Status.APPLIED && edits.isEmpty()) {
            throw new IllegalArgumentException("applied rename must include at least one edit");
        }
        if (status != Status.APPLIED && !edits.isEmpty()) {
            throw new IllegalArgumentException(
                    "refused or unsupported rename must not include edits");
        }
    }

    public static FrontendRenameResult unsupported() {
        return new FrontendRenameResult(Status.UNSUPPORTED, "unsupported", List.of());
    }

    public static FrontendRenameResult refused(final String message) {
        final String reason =
                message == null || message.isBlank() ? "not renameable" : message.trim();
        return new FrontendRenameResult(Status.REFUSED, reason, List.of());
    }

    public static FrontendRenameResult applied(final List<FrontendRenameEdit> edits) {
        return new FrontendRenameResult(Status.APPLIED, "", edits);
    }

    public boolean applied() {
        return status == Status.APPLIED;
    }
}
