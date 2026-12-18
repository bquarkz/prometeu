package p.studio.api.execution;

import java.util.List;
import java.util.Objects;

public record ExecutionSnapshot(
        ExecutionState state,
        List<ExecutionLogEntry> logs,
        List<ExecutionDiagnostic> diagnostics,
        List<DebugBreakpointBinding> breakpoints) {
    public ExecutionSnapshot(ExecutionState state, List<ExecutionLogEntry> logs) {
        this(state, logs, List.of(), List.of());
    }

    public ExecutionSnapshot(
            ExecutionState state,
            List<ExecutionLogEntry> logs,
            List<ExecutionDiagnostic> diagnostics) {
        this(state, logs, diagnostics, List.of());
    }

    public ExecutionSnapshot {
        Objects.requireNonNull(state, "state");
        logs = List.copyOf(Objects.requireNonNull(logs, "logs"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        breakpoints = List.copyOf(Objects.requireNonNull(breakpoints, "breakpoints"));
    }
}
