package p.studio.api.execution;

import java.util.Objects;

/** Static presentation values: no editor document, live path or source-opening port. */
public record ExecutionDiagnostic(RuntimeDiagnostic fault, Excerpt excerpt) {
    public record Excerpt(
            String buildId,
            String logicalPath,
            String sourceKind,
            String revision,
            int line,
            int column,
            String text,
            boolean truncated,
            String availability) {}

    public ExecutionDiagnostic {
        Objects.requireNonNull(fault);
        Objects.requireNonNull(excerpt);
    }
}
