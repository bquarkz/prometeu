package p.studio.api.automation;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import p.studio.api.operation.OperationSnapshot;
import p.studio.api.values.ValueMaps;

public record AutomationSnapshot(
        Path projectRoot,
        ControlState state,
        boolean handoffPending,
        boolean closed,
        int manualOperations,
        TaskIdentity task,
        OperationSnapshot operation,
        CanonicalCapture capture,
        boolean stale,
        List<String> diagnostics,
        List<String> calls,
        Map<String, Object> diagnosticResult,
        RuntimeObservation runtimeObservation,
        ControlObservation controlObservation,
        RuntimeObservation operationObservation) {
    public AutomationSnapshot(
            Path root,
            ControlState state,
            boolean pending,
            boolean closed,
            int manualOperations,
            TaskIdentity task,
            OperationSnapshot operation,
            CanonicalCapture capture,
            boolean stale,
            List<String> diagnostics,
            List<String> calls,
            Map<String, Object> diagnosticResult,
            RuntimeObservation runtime,
            ControlObservation control) {
        this(
                root,
                state,
                pending,
                closed,
                manualOperations,
                task,
                operation,
                capture,
                stale,
                diagnostics,
                calls,
                diagnosticResult,
                runtime,
                control,
                null);
    }

    public AutomationSnapshot(
            Path root,
            ControlState state,
            boolean pending,
            boolean closed,
            int manualOperations,
            TaskIdentity task,
            OperationSnapshot operation,
            CanonicalCapture capture,
            boolean stale,
            List<String> diagnostics,
            List<String> calls,
            Map<String, Object> diagnosticResult) {
        this(
                root,
                state,
                pending,
                closed,
                manualOperations,
                task,
                operation,
                capture,
                stale,
                diagnostics,
                calls,
                diagnosticResult,
                RuntimeObservation.unknown(null, null),
                null);
    }

    public AutomationSnapshot(
            Path root,
            ControlState state,
            boolean pending,
            boolean closed,
            int manualOperations,
            TaskIdentity task,
            OperationSnapshot operation,
            CanonicalCapture capture,
            boolean stale,
            List<String> diagnostics,
            List<String> calls) {
        this(
                root,
                state,
                pending,
                closed,
                manualOperations,
                task,
                operation,
                capture,
                stale,
                diagnostics,
                calls,
                Map.of());
    }

    public AutomationSnapshot {
        diagnostics = List.copyOf(diagnostics);
        calls = List.copyOf(calls);
        diagnosticResult = ValueMaps.object(diagnosticResult);
    }

    public boolean manualAllowed() {
        return !closed && !handoffPending && state == ControlState.MANUAL;
    }

    public boolean canGrant() {
        return manualAllowed() && manualOperations == 0;
    }

    public boolean canReclaim() {
        return !closed && state != ControlState.MANUAL;
    }
}
