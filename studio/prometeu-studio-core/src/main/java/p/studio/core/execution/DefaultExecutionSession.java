package p.studio.core.execution;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import p.studio.api.execution.*;
import p.studio.api.operation.OperationSubscription;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.api.shipper.ShipperLogEntry;

public final class DefaultExecutionSession implements ExecutionSession {
    private final Object monitor = new Object();
    private final ExecutionLogStore logs = new ExecutionLogStore();
    private final CopyOnWriteArrayList<Consumer<ExecutionSnapshot>> listeners =
            new CopyOnWriteArrayList<>();
    private ExecutionState state = ExecutionState.IDLE;
    private p.studio.api.execution.ExecutionSources retained =
            p.studio.api.execution.ExecutionSources.EMPTY;
    private p.studio.api.execution.ExecutionSources candidate =
            p.studio.api.execution.ExecutionSources.EMPTY;
    private String retainedRun = "", candidateRun = "";
    private boolean closed, retainedAcceptsDiagnostics;
    private String operationId = "";
    private p.studio.api.execution.ExecutionDiagnostic lastDiagnostic, attemptDiagnostic;
    private List<DebugBreakpointBinding> breakpointBindings = List.of();
    private ExecutionSnapshot.DebugSources debugSources;

    @Override
    public ExecutionSnapshot snapshot() {
        synchronized (monitor) {
            return snapshotLocked();
        }
    }

    @Override
    public OperationSubscription subscribe(Consumer<ExecutionSnapshot> listener) {
        final Consumer<ExecutionSnapshot> safeListener =
                Objects.requireNonNull(listener, "listener");
        listeners.add(safeListener);
        safeListener.accept(snapshot());
        return () -> listeners.remove(safeListener);
    }

    @Override
    public void beginPreparationCycle() {
        synchronized (monitor) {
            if (closed) throw new IllegalStateException("Execution session is closed");
            retainedAcceptsDiagnostics = false;
            operationId = "";
            breakpointBindings = List.of();
            debugSources = null;
            candidate = p.studio.api.execution.ExecutionSources.EMPTY;
            candidateRun = "";
            attemptDiagnostic = null;
        }
        publish(transitionLocked(ExecutionState.PREPARING, true));
    }

    @Override
    public void setLogOperation(String id) {
        synchronized (monitor) {
            if (!closed) operationId = Objects.requireNonNull(id);
        }
    }

    @Override
    public void prepareSources(String runId, p.studio.api.execution.ExecutionSources sources) {
        synchronized (monitor) {
            if (closed) return;
            candidateRun = runId;
            candidate = Objects.requireNonNull(sources);
        }
    }

    @Override
    public void admitSources(String runId, String programSha256) {
        synchronized (monitor) {
            if (closed) throw new IllegalStateException("Execution session is closed");
            if (!candidateRun.equals(runId))
                throw new IllegalStateException("Stale execution source admission");
            if (!candidate.programSha256().isEmpty()
                    && !candidate.programSha256().equals(programSha256))
                throw new IllegalStateException(
                        "Loaded program does not match captured compilation");
            retained = candidate;
            retainedRun = runId;
            candidate = p.studio.api.execution.ExecutionSources.EMPTY;
            candidateRun = "";
            lastDiagnostic = null;
            attemptDiagnostic = null;
            retainedAcceptsDiagnostics = true;
            if (!retained.programSha256().isEmpty()) {
                var sources =
                        retained.sources().values().stream()
                                .filter(source ->
                                        source.reference() != null
                                                && !source.kind().equals("source"))
                                .sorted(
                                        java.util.Comparator.comparing(
                                                        p.studio.api.execution.ExecutionSources
                                                                        .Source
                                                                ::logicalPath)
                                                .thenComparingInt(
                                                        p.studio.api.execution.ExecutionSources
                                                                        .Source
                                                                ::fileId))
                                .toList();
                debugSources = new ExecutionSnapshot.DebugSources(runId, programSha256, sources);
            }
        }
    }

    @Override
    public void discardCandidate(String runId) {
        synchronized (monitor) {
            if (candidateRun.equals(runId)) {
                candidateRun = "";
                candidate = p.studio.api.execution.ExecutionSources.EMPTY;
            }
        }
    }

    @Override
    public void recordBreakpointBindings(String runId, List<DebugBreakpointBinding> bindings) {
        ExecutionSnapshot snapshot;
        synchronized (monitor) {
            if (closed || !retainedRun.equals(runId) || !retainedAcceptsDiagnostics) return;
            if (bindings.stream()
                    .anyMatch(b ->
                            !b.runId().equals(runId)
                                    || !b.programSha256().equals(retained.programSha256())))
                throw new IllegalArgumentException("Mismatched breakpoint generation");
            breakpointBindings = List.copyOf(bindings);
            snapshot = snapshotLocked();
        }
        publish(snapshot);
    }

    @Override
    public void markBreakpointHit(String runId, long pc) {
        updateBreakpointHit(runId, pc);
    }

    @Override
    public void clearBreakpointHit(String runId) {
        updateBreakpointHit(runId, -1);
    }

    @Override
    public void markBreakpointsUpdating(String runId) {
        ExecutionSnapshot snapshot;
        synchronized (monitor) {
            if (closed || !retainedRun.equals(runId) || !retainedAcceptsDiagnostics) return;
            breakpointBindings =
                    breakpointBindings.stream()
                            .map(binding ->
                                    binding.pc() == null
                                            ? binding
                                            : new DebugBreakpointBinding(
                                                    binding.intent(),
                                                    binding.runId(),
                                                    binding.programSha256(),
                                                    DebugBreakpointBinding.Status.UPDATING,
                                                    binding.pc()))
                            .toList();
            snapshot = snapshotLocked();
        }
        publish(snapshot);
    }

    private void updateBreakpointHit(String runId, long pc) {
        ExecutionSnapshot snapshot;
        synchronized (monitor) {
            if (closed || !retainedRun.equals(runId) || !retainedAcceptsDiagnostics) return;
            breakpointBindings =
                    breakpointBindings.stream()
                            .map(binding -> {
                                if (binding.pc() == null
                                        || binding.status()
                                                == DebugBreakpointBinding.Status.UPDATING)
                                    return binding;
                                var status =
                                        binding.pc() == pc
                                                ? DebugBreakpointBinding.Status.HIT
                                                : DebugBreakpointBinding.Status.CONFIRMED;
                                return new DebugBreakpointBinding(
                                        binding.intent(),
                                        binding.runId(),
                                        binding.programSha256(),
                                        status,
                                        binding.pc());
                            })
                            .toList();
            snapshot = snapshotLocked();
        }
        publish(snapshot);
    }

    @Override
    public void recordDiagnostic(p.studio.api.execution.RuntimeDiagnostic diagnostic) {
        final p.studio.api.execution.ExecutionSources source;
        synchronized (monitor) {
            if (retainedAcceptsDiagnostics && diagnostic.runId().equals(retainedRun))
                source = retained;
            else if (diagnostic.runId().equals(candidateRun)) source = candidate;
            else return;
        }
        var resolved = ExecutionExcerpts.resolve(diagnostic, source);
        final ExecutionSnapshot snapshot;
        synchronized (monitor) {
            if (retainedAcceptsDiagnostics && diagnostic.runId().equals(retainedRun)) {
                if (lastDiagnostic == null) lastDiagnostic = resolved;
            } else if (diagnostic.runId().equals(candidateRun)) {
                if (attemptDiagnostic == null) attemptDiagnostic = resolved;
            } else return;
            snapshot = snapshotLocked();
        }
        publish(snapshot);
    }

    @Override
    public void transitionToPrepareFailed() {
        publish(transitionLocked(ExecutionState.PREPARE_FAILED, false));
    }

    @Override
    public void transitionToConnecting() {
        publish(transitionLocked(ExecutionState.CONNECTING, false));
    }

    @Override
    public void transitionToRunning() {
        publish(transitionLocked(ExecutionState.RUNNING, false));
    }

    @Override
    public void transitionToPausing() {
        publish(transitionLocked(ExecutionState.PAUSING, false));
    }

    @Override
    public void transitionToPaused() {
        publish(transitionLocked(ExecutionState.PAUSED, false));
    }

    @Override
    public void transitionToResuming() {
        publish(transitionLocked(ExecutionState.RESUMING, false));
    }

    @Override
    public void transitionToStopping() {
        publish(transitionLocked(ExecutionState.STOPPING, false));
    }

    @Override
    public void transitionToRuntimeFailed() {
        publish(transitionLocked(ExecutionState.RUNTIME_FAILED, false));
    }

    @Override
    public void transitionToStopped() {
        publish(transitionLocked(ExecutionState.STOPPED, false));
    }

    @Override
    public void resetToIdle() {
        publish(transitionLocked(ExecutionState.IDLE, false));
    }

    @Override
    public void appendShipperLog(ShipperLogEntry entry) {
        final ShipperLogEntry safeEntry = Objects.requireNonNull(entry, "entry");
        appendLog(
                switch (safeEntry.source()) {
                    case BUILD -> ExecutionLogSource.BUILD;
                    case PACK_VALIDATION -> ExecutionLogSource.PACK_VALIDATION;
                    case PACK -> ExecutionLogSource.PACK;
                    case MANIFEST -> ExecutionLogSource.MANIFEST;
                },
                switch (safeEntry.severity()) {
                    case TRACE -> ExecutionLogSeverity.TRACE;
                    case DEBUG -> ExecutionLogSeverity.DEBUG;
                    case INFO -> ExecutionLogSeverity.INFO;
                    case WARN -> ExecutionLogSeverity.WARN;
                    case ERROR -> ExecutionLogSeverity.ERROR;
                },
                safeEntry.event(),
                safeEntry.timestamp());
    }

    @Override
    public void appendRuntimeLog(ExecutionLogSeverity severity, String message) {
        appendRuntimeLog(severity, message, Instant.now());
    }

    @Override
    public void appendRuntimeLog(ExecutionLogSeverity severity, String message, Instant timestamp) {
        appendLog(ExecutionLogSource.RUNTIME, severity, message, timestamp);
    }

    @Override
    public void close() {
        final ExecutionState current = snapshot().state();
        if (current == ExecutionState.PREPARING
                || current == ExecutionState.CONNECTING
                || current == ExecutionState.RUNNING
                || current == ExecutionState.PAUSING
                || current == ExecutionState.PAUSED
                || current == ExecutionState.RESUMING
                || current == ExecutionState.STOPPING) {
            transitionToStopped();
        }
        listeners.clear();
        synchronized (monitor) {
            closed = true;
            retainedAcceptsDiagnostics = false;
            retained = candidate = p.studio.api.execution.ExecutionSources.EMPTY;
            retainedRun = candidateRun = "";
            debugSources = null;
            lastDiagnostic = attemptDiagnostic = null;
        }
    }

    @Override
    public ExecutionLogPage queryLogs(ExecutionLogQuery query) {
        synchronized (monitor) {
            return logs.query(query);
        }
    }

    @Override
    public String exportLogs(ExecutionLogQuery query) {
        return logs.export(queryLogs(query));
    }

    @Override
    public void exportLogsTo(ExecutionLogQuery query, Path target) throws IOException {
        String json = exportLogs(query);
        Path output = target.toAbsolutePath().normalize();
        Path directory = output.getParent();
        if (directory == null) throw new IOException("Log export requires a destination file");
        Path temporary = Files.createTempFile(directory, ".studio-logs-", ".json");
        try {
            Files.writeString(temporary, json);
            try {
                Files.move(
                        temporary,
                        output,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override
    public void appendRuntimeLog(RuntimeLogEntry entry) {
        final ExecutionSnapshot snapshot;
        synchronized (monitor) {
            if (closed) return;
            for (var item : entry.entries())
                logs.add(
                        ExecutionLogSource.RUNTIME,
                        item.severity(),
                        item.timestamp(),
                        contextualize(item.event()));
            if (entry.health() != null) logs.health(entry.health());
            if (entry.event() != null
                    && !logs.add(
                            ExecutionLogSource.RUNTIME,
                            entry.severity(),
                            entry.timestamp(),
                            contextualize(entry.event()))
                    && entry.health() == null) return;
            snapshot = snapshotLocked();
        }
        publish(snapshot);
    }

    private void appendLog(
            ExecutionLogSource source,
            ExecutionLogSeverity severity,
            String message,
            Instant timestamp) {
        var text = LogValue.text(message);
        appendLog(
                source,
                severity,
                StructuredLogEvent.local(
                        source == ExecutionLogSource.RUNTIME ? "runtime.output" : "studio.output",
                        source.name().toLowerCase(java.util.Locale.ROOT),
                        "{text}",
                        java.util.Map.of("text", text)),
                timestamp);
    }

    private void appendLog(
            ExecutionLogSource source,
            ExecutionLogSeverity severity,
            StructuredLogEvent event,
            Instant timestamp) {
        final ExecutionSnapshot snapshot;
        synchronized (monitor) {
            if (closed) return;
            logs.add(source, severity, timestamp, contextualize(event));
            snapshot = snapshotLocked();
        }
        publish(snapshot);
    }

    private StructuredLogEvent contextualize(StructuredLogEvent event) {
        var sources = retainedAcceptsDiagnostics ? retained : candidate;
        var run = retainedAcceptsDiagnostics ? retainedRun : candidateRun;
        var context = new java.util.LinkedHashMap<String, String>();
        if (!run.isEmpty()) context.put("runId", run);
        if (!operationId.isEmpty()) context.put("operationId", operationId);
        if (!sources.buildId().isEmpty()) context.put("buildId", sources.buildId());
        if (!sources.programSha256().isEmpty())
            context.put("programSha256", sources.programSha256());
        return context.isEmpty() ? event : event.withContext(context);
    }

    private ExecutionSnapshot transitionLocked(ExecutionState target, boolean clearLogs) {
        final ExecutionSnapshot snapshot;
        synchronized (monitor) {
            ensureTransitionAllowed(state, Objects.requireNonNull(target, "target"));
            state = target;
            if (clearLogs) {
                logs.clear();
            }
            snapshot = snapshotLocked();
        }
        return snapshot;
    }

    private ExecutionSnapshot snapshotLocked() {
        var diagnostics = new ArrayList<p.studio.api.execution.ExecutionDiagnostic>(2);
        if (attemptDiagnostic != null) diagnostics.add(attemptDiagnostic);
        if (lastDiagnostic != null) diagnostics.add(lastDiagnostic);
        boolean active =
                state == ExecutionState.CONNECTING
                        || state == ExecutionState.RUNNING
                        || state == ExecutionState.PAUSING
                        || state == ExecutionState.PAUSED
                        || state == ExecutionState.RESUMING;
        return new ExecutionSnapshot(
                state,
                logs.entries(),
                diagnostics,
                active ? breakpointBindings : List.of(),
                debugSources);
    }

    private static void ensureTransitionAllowed(ExecutionState current, ExecutionState next) {
        if (current == next) return;
        final boolean allowed =
                switch (current) {
                    case IDLE -> next == ExecutionState.PREPARING;
                    case PREPARING ->
                            next == ExecutionState.PREPARE_FAILED
                                    || next == ExecutionState.CONNECTING
                                    || next == ExecutionState.STOPPING
                                    || next == ExecutionState.STOPPED;
                    case PREPARE_FAILED ->
                            next == ExecutionState.IDLE || next == ExecutionState.PREPARING;
                    case CONNECTING ->
                            next == ExecutionState.RUNNING
                                    || next == ExecutionState.PAUSED
                                    || next == ExecutionState.STOPPING
                                    || next == ExecutionState.RUNTIME_FAILED
                                    || next == ExecutionState.STOPPED;
                    case RUNNING ->
                            next == ExecutionState.PAUSING
                                    || next == ExecutionState.PAUSED
                                    || next == ExecutionState.STOPPING
                                    || next == ExecutionState.STOPPED
                                    || next == ExecutionState.RUNTIME_FAILED;
                    case PAUSING ->
                            next == ExecutionState.PAUSED
                                    || next == ExecutionState.RUNNING
                                    || next == ExecutionState.STOPPING
                                    || next == ExecutionState.STOPPED
                                    || next == ExecutionState.RUNTIME_FAILED;
                    case PAUSED ->
                            next == ExecutionState.RESUMING
                                    || next == ExecutionState.STOPPING
                                    || next == ExecutionState.STOPPED
                                    || next == ExecutionState.RUNTIME_FAILED;
                    case RESUMING ->
                            next == ExecutionState.RUNNING
                                    || next == ExecutionState.PAUSED
                                    || next == ExecutionState.STOPPING
                                    || next == ExecutionState.STOPPED
                                    || next == ExecutionState.RUNTIME_FAILED;
                    case STOPPING ->
                            next == ExecutionState.STOPPED
                                    || next == ExecutionState.PAUSED
                                    || next == ExecutionState.RUNTIME_FAILED;
                    case RUNTIME_FAILED, STOPPED ->
                            next == ExecutionState.IDLE || next == ExecutionState.PREPARING;
                };
        if (!allowed)
            throw new IllegalStateException(
                    "illegal execution transition: " + current + " -> " + next);
    }

    private void publish(ExecutionSnapshot snapshot) {
        listeners.forEach(listener -> listener.accept(snapshot));
    }
}
