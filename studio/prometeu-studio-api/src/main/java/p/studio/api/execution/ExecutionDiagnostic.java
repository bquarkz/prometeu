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
            String availability,
            ExecutionSources.Source source) {
        public Excerpt(
                String buildId,
                String logicalPath,
                String sourceKind,
                String revision,
                int line,
                int column,
                String text,
                boolean truncated,
                String availability) {
            this(
                    buildId,
                    logicalPath,
                    sourceKind,
                    revision,
                    line,
                    column,
                    text,
                    truncated,
                    availability,
                    null);
        }
    }

    public ExecutionDiagnostic {
        Objects.requireNonNull(fault);
        Objects.requireNonNull(excerpt);
    }
}
