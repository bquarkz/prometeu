package p.studio.language.api;

import java.util.List;
import java.util.Objects;

public record StructureResult<T>(StructureStatus status, List<T> items) {
    public StructureResult {
        Objects.requireNonNull(status);
        items = List.copyOf(items);
        if (!items.isEmpty()
                && (status == StructureStatus.UNAVAILABLE || status == StructureStatus.FAILED))
            throw new IllegalArgumentException("Unusable result cannot carry items");
    }
}
