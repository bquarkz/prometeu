package p.studio.compiler.services;

import java.util.List;
import java.util.Objects;

public record FrontendStructureResult<T>(FrontendStructureStatus status, List<T> items) {
    public FrontendStructureResult {
        Objects.requireNonNull(status);
        items = List.copyOf(items);
        if (!items.isEmpty()
                && (status == FrontendStructureStatus.UNAVAILABLE
                        || status == FrontendStructureStatus.FAILED))
            throw new IllegalArgumentException("Unusable result cannot carry items");
    }
}
