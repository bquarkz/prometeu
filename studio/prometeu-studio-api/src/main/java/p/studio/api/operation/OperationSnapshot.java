package p.studio.api.operation;

import java.time.Instant;
import java.util.Objects;

public record OperationSnapshot(
        OperationId id,
        OperationState state,
        Instant updatedAt,
        String summary) {
    public OperationSnapshot {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(updatedAt, "updatedAt");
        summary = Objects.requireNonNullElse(summary, "");
    }
}
