package p.studio.api.operation;

import java.util.Objects;

public record OperationId(String value) {
    public OperationId {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("value must not be blank");
        }
    }
}
