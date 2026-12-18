package p.studio.api.execution;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.function.Consumer;
import p.studio.api.operation.OperationSubscription;
import p.studio.api.shipper.ShipperLogEntry;

public interface ExecutionSession extends AutoCloseable {
    ExecutionSnapshot snapshot();

    OperationSubscription subscribe(Consumer<ExecutionSnapshot> listener);

    default ExecutionLogPage queryLogs(ExecutionLogQuery query) {
        return ExecutionLogPage.query(snapshot().logs(), query, LogHealth.EMPTY, 0);
    }

    default String exportLogs(ExecutionLogQuery query) {
        throw new UnsupportedOperationException();
    }

    /** Writes a UTF-8 JSON snapshot of the requested log page to the selected destination. */
    default void exportLogsTo(ExecutionLogQuery query, Path target) throws IOException {
        throw new UnsupportedOperationException();
    }

    default void appendRuntimeLog(p.studio.api.runtime.RuntimeLogEntry entry) {
        entry.entries().forEach(this::appendRuntimeLog);
        if (entry.event() != null)
            appendRuntimeLog(entry.severity(), entry.message(), entry.timestamp());
    }

    void beginPreparationCycle();

    default void setLogOperation(String operationId) {}

    default void prepareSources(String runId, ExecutionSources sources) {}

    default void admitSources(String runId, String programSha256) {}

    default void discardCandidate(String runId) {}

    default void recordDiagnostic(RuntimeDiagnostic diagnostic) {}

    default void recordBreakpointBindings(
            String runId, java.util.List<DebugBreakpointBinding> bindings) {}

    default void markBreakpointHit(String runId, long pc) {}

    default void clearBreakpointHit(String runId) {}

    default void markBreakpointsUpdating(String runId) {}

    void transitionToPrepareFailed();

    void transitionToConnecting();

    void transitionToRunning();

    default void transitionToPausing() {
        throw new UnsupportedOperationException();
    }

    default void transitionToPaused() {
        throw new UnsupportedOperationException();
    }

    default void transitionToResuming() {
        throw new UnsupportedOperationException();
    }

    default void transitionToStopping() {
        throw new UnsupportedOperationException();
    }

    void transitionToRuntimeFailed();

    void transitionToStopped();

    void resetToIdle();

    void appendShipperLog(ShipperLogEntry entry);

    void appendRuntimeLog(ExecutionLogSeverity severity, String message);

    void appendRuntimeLog(ExecutionLogSeverity severity, String message, Instant timestamp);

    @Override
    void close();
}
