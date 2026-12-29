package p.studio.core.execution;

import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.operation.*;
import p.studio.api.project.*;
import p.studio.api.shipper.*;
import p.studio.core.runtime.*;

/** Interactive session lifecycle. Process completion, rather than a click, releases authority. */
final class InteractiveExecutionController implements ExecutionController {
    private final Object monitor = new Object();
    private final ProjectReference project;
    private final ProjectLocalStudioSetup setup;
    private final ExecutionSession session;
    private final Shipper shipper;
    private final RuntimeGateway runtime;
    private final OperationExecutor operations;
    private final ProjectAccess access;
    private final PlayOptions options;
    private Attempt attempt;
    private volatile boolean closed;

    private static final class Attempt {
        final String runId = java.util.UUID.randomUUID().toString().replace("-", "");
        final ManualLease lease;
        volatile RuntimeConnection connection;
        volatile OperationHandle<ExecutionSnapshot> play;
        volatile OperationHandle<ShipperPrepareResult> preparation;
        volatile boolean stopping, pauseOnReady, breakpointStopped, startFailed;
        boolean stepping;
        DebugInspection.Step lineStep;
        p.studio.api.execution.ExecutionDiagnostic.Excerpt stepOrigin;
        long frameDepth;
        int sameLineSteps;
        long stepGeneration;
        long lastBreakpointPc = -1;
        long selectedFrame;
        long framesPause = -1;
        final java.util.Map<Long, DebugInspection.Frame> debugFrames = new java.util.HashMap<>();
        DebugInspectionEpoch.Token editableToken;
        final java.util.Map<Integer, DebugInspection.Value>
                editableLocals = new java.util.HashMap<>(),
                editableGlobals = new java.util.HashMap<>();
        ExecutionSources capture = ExecutionSources.EMPTY;
        CompletableFuture<Void> breakpointUpdates = CompletableFuture.completedFuture(null);
        long breakpointUpdateVersion;
        List<ProjectLocalStudioState.CodeBreakpoint> breakpointIntents = List.of();
        Set<ProjectLocalStudioState.CodeDocumentRef> watchedSources = Set.of();
        AutoCloseable breakpointObservation;
        final DebugInspectionEpoch inspection = new DebugInspectionEpoch();
        boolean released;
        CompletableFuture<Void> stop;

        Attempt(ManualLease lease) {
            this.lease = lease;
        }
    }

    InteractiveExecutionController(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            ExecutionSession session,
            Shipper shipper,
            RuntimeGateway runtime,
            OperationExecutor operations,
            ProjectAccess access,
            PlayOptions options) {
        this.project = project;
        this.setup = setup;
        this.session = session;
        this.shipper = shipper;
        this.runtime = runtime;
        this.operations = operations;
        this.access = access;
        this.options = options;
    }

    @Override
    public OperationHandle<ExecutionSnapshot> play() {
        synchronized (monitor) {
            if (closed) throw new IllegalStateException("Execution controller is closed");
            if (attempt != null && !attempt.released) {
                if (attempt.play != null) return attempt.play;
                throw new ControlDeniedException(ControlResult.Status.BUSY);
            }
            Attempt a = new Attempt(access.enterExecution(project.rootPath()));
            attempt = a;
            a.lease.onProjectClose(() -> stopAttempt(a));
            session.beginPreparationCycle();
            session.prepareSources(a.runId, ExecutionSources.EMPTY);
            try {
                a.play = operations.submit("Play " + project.name(), () -> start(a));
                session.setLogOperation(a.play.id().value());
                a.play.termination()
                        .whenComplete((v, f) -> {
                            synchronized (monitor) {
                                if (a.connection == null) {
                                    if (a.stopping) stoppedWithoutProcess(a);
                                    release(a);
                                }
                            }
                        });
                return a.play;
            } catch (RuntimeException failure) {
                release(a);
                session.transitionToPrepareFailed();
                throw failure;
            }
        }
    }

    private ExecutionSnapshot start(Attempt a) {
        try {
            if (a.stopping) return session.snapshot();
            a.preparation =
                    access.prepareExecution(
                            project.rootPath(),
                            () -> shipper.preparePlay(project, setup, session::appendShipperLog));
            if (a.stopping) a.preparation.cancel();
            ShipperPrepareResult prepared = a.preparation.completion().toCompletableFuture().join();
            a.preparation.termination().toCompletableFuture().join();
            if (a.stopping) return session.snapshot();
            if (!prepared.success()) {
                session.recordDiagnostic(
                        RuntimeDiagnostic.failure(
                                a.runId,
                                "preparation",
                                prepared.diagnostics().isEmpty()
                                        ? "Preparation failed"
                                        : prepared.diagnostics().toString()));
                session.transitionToPrepareFailed();
                return session.snapshot();
            }
            session.prepareSources(a.runId, prepared.executionSources());
            a.capture = prepared.executionSources();
            session.transitionToConnecting();
            RuntimeConnection connection =
                    runtime.startCartridge(
                            prepared.manifestPath() == null
                                    ? project.rootPath().resolve("build")
                                    : prepared.manifestPath().getParent(),
                            project,
                            setup,
                            (p.studio.core.runtime.RuntimeLogSink)
                                    log -> {
                                        synchronized (monitor) {
                                            if (attempt == a && !closed)
                                                session.appendRuntimeLog(log);
                                        }
                                    },
                            options,
                            a.runId,
                            prepared.executionSources(),
                            diagnostic -> {
                                synchronized (monitor) {
                                    if (attempt == a && !closed)
                                        session.recordDiagnostic(diagnostic);
                                }
                            });
            a.inspection.begin(a.runId, connection.verifiedProgramSha256());
            connection.onDebugStop(stop -> debugStopped(a, connection, stop));
            synchronized (monitor) {
                a.connection = connection;
            }
            connection
                    .completion()
                    .whenComplete((code, failure) -> exited(a, connection, code, failure));
            if (a.stopping) {
                connection.stopAsync().join();
                return session.snapshot();
            }
            session.admitSources(a.runId, connection.verifiedProgramSha256());
            if (options.debug()) {
                var bindings =
                        BreakpointBinder.bind(
                                project,
                                a.runId,
                                prepared.executionSources(),
                                options.breakpoints(),
                                connection,
                                runtime,
                                () -> a.stopping || closed);
                synchronized (monitor) {
                    if (a.stopping || attempt != a || a.connection != connection)
                        return session.snapshot();
                    session.recordBreakpointBindings(a.runId, bindings);
                }
            }
            boolean paused = a.pauseOnReady;
            if (paused) connection.pause().join();
            connection.startExecution().join();
            synchronized (monitor) {
                if (attempt == a && a.connection == connection && !a.stopping) {
                    if (paused || a.breakpointStopped) {
                        a.inspection.paused();
                        session.transitionToPaused();
                    } else session.transitionToRunning();
                    if (options.debug() && a.breakpointUpdateVersion == 0) {
                        a.breakpointIntents = options.breakpoints();
                        observeBreakpointSources(a);
                    }
                }
            }
            if (a.pauseOnReady && !paused && !a.stopping) pause();
        } catch (Throwable failure) {
            Throwable cause = cause(failure);
            RuntimeConnection cleanup = null;
            synchronized (monitor) {
                if (attempt == a && !closed && !a.stopping)
                    session.recordDiagnostic(
                            RuntimeDiagnostic.failure(
                                    a.runId,
                                    session.snapshot().state() == ExecutionState.PREPARING
                                            ? "preparation"
                                            : "connection",
                                    message(cause)));
                if (attempt == a && a.connection == null) {
                    if (a.stopping) {
                        /* Actual worker termination owns the final state and lease. */
                    } else {
                        log("Play failed: " + message(cause));
                        if (session.snapshot().state() == ExecutionState.PREPARING)
                            session.transitionToPrepareFailed();
                        else session.transitionToRuntimeFailed();
                    }
                } else if (attempt == a && !a.stopping) {
                    a.startFailed = true;
                    cleanup = a.connection;
                    log("Runtime startup failed: " + message(cause));
                    session.transitionToRuntimeFailed();
                }
            }
            if (cleanup != null)
                try {
                    cleanup.stopAsync().join();
                } catch (Throwable cleanupFailure) {
                    log("Runtime cleanup failed: " + message(cause(cleanupFailure)));
                }
        } finally {
            OperationHandle<ShipperPrepareResult> preparation = a.preparation;
            if (preparation != null)
                try {
                    preparation.termination().toCompletableFuture().join();
                } catch (CompletionException | CancellationException ignored) {
                }
            a.preparation = null;
            session.discardCandidate(a.runId);
        }
        return session.snapshot();
    }

    @Override
    public OperationHandle<ExecutionSnapshot> pause() {
        return changePause(true);
    }

    @Override
    public void selectDebugFrame(long frame) {
        synchronized (monitor) {
            Attempt a = pausedDebugAttempt();
            if (frame < 0 || frame > 0xffff_ffffL)
                throw new IllegalArgumentException("Invalid frame");
            a.inspection.selectFrame();
            a.selectedFrame = frame;
        }
    }

    @Override
    public Object debugObservationIdentity() {
        synchronized (monitor) {
            try {
                return pausedDebugAttempt().inspection.token();
            } catch (IllegalStateException unavailable) {
                return null;
            }
        }
    }

    @Override
    public CompletionStage<Void> updateDebugBreakpoints(
            java.util.List<p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint> points) {
        var desired = java.util.List.copyOf(points);
        if (desired.size() > 4096) throw new IllegalArgumentException("Too many breakpoints");
        synchronized (monitor) {
            if (!options.debug()) return CompletableFuture.completedFuture(null);
            Attempt a = attempt;
            var state = session.snapshot().state();
            if (a == null
                    || a.connection == null
                    || a.stopping
                    || (state != ExecutionState.RUNNING
                            && state != ExecutionState.PAUSED
                            && state != ExecutionState.PAUSING
                            && state != ExecutionState.RESUMING))
                throw new IllegalStateException("Debug session cannot update breakpoints now");
            var connection = a.connection;
            a.breakpointIntents = desired;
            observeBreakpointSources(a);
            long version = ++a.breakpointUpdateVersion;
            session.markBreakpointsUpdating(a.runId);
            var next =
                    a.breakpointUpdates
                            .handle((v, e) -> null)
                            .thenRunAsync(() -> {
                                var bindings =
                                        reconcileBreakpoints(a, connection, desired, version);
                                if (bindings == null) return;
                                synchronized (monitor) {
                                    if (attempt != a
                                            || a.connection != connection
                                            || a.stopping
                                            || version != a.breakpointUpdateVersion) return;
                                    session.recordBreakpointBindings(a.runId, bindings);
                                    if (session.snapshot().state() == ExecutionState.PAUSED
                                            && a.lastBreakpointPc >= 0)
                                        session.markBreakpointHit(a.runId, a.lastBreakpointPc);
                                }
                            });
            a.breakpointUpdates = next;
            return next;
        }
    }

    private void observeBreakpointSources(Attempt a) {
        var enabled =
                a.breakpointIntents.stream()
                        .filter(ProjectLocalStudioState.CodeBreakpoint::enabled)
                        .map(ProjectLocalStudioState.CodeBreakpoint::source)
                        .collect(Collectors.toUnmodifiableSet());
        var installed =
                enabled.stream()
                        .filter(ref ->
                                ref.kind()
                                        == ProjectLocalStudioState.CodeDocumentRef.Kind.INSTALLED)
                        .collect(Collectors.toUnmodifiableSet());
        var files =
                enabled.stream()
                        .filter(ref ->
                                switch (ref.kind()) {
                                    case FILE, SOLUTION -> true;
                                    default -> false;
                                })
                        .collect(Collectors.toUnmodifiableSet());
        boolean hasFileIntent =
                files.stream()
                        .anyMatch(ref ->
                                ref.kind() == ProjectLocalStudioState.CodeDocumentRef.Kind.FILE);
        var dependencies =
                a.capture.sources().values().stream()
                        .filter(source ->
                                source.kind().equals("dependency")
                                        && (hasFileIntent
                                                || source.reference() != null
                                                        && files.contains(source.reference())))
                        .toList();
        var watched =
                java.util.stream.Stream.concat(
                                installed.stream(),
                                dependencies.isEmpty()
                                        ? java.util.stream.Stream.empty()
                                        : files.stream())
                        .collect(Collectors.toUnmodifiableSet());
        if (watched.equals(a.watchedSources)) return;
        closeBreakpointObservation(a);
        a.watchedSources = watched;
        if (watched.isEmpty()) return;
        Runnable changed =
                () ->
                        CompletableFuture.runAsync(() -> {
                            synchronized (monitor) {
                                if (attempt != a
                                        || a.connection == null
                                        || a.stopping
                                        || closed
                                        || a.watchedSources != watched) return;
                                updateDebugBreakpoints(a.breakpointIntents);
                            }
                        });
        var catalogObservation =
                installed.isEmpty()
                        ? (AutoCloseable) () -> {}
                        : runtime.observeInstalledSources(project, installed, changed);
        var diskObservation =
                dependencies.isEmpty()
                        ? (AutoCloseable) () -> {}
                        : new DependencyBreakpointObservation(
                                project.rootPath(), dependencies, files, changed);
        a.breakpointObservation =
                () -> {
                    try {
                        catalogObservation.close();
                    } finally {
                        diskObservation.close();
                    }
                };
    }

    private static void closeBreakpointObservation(Attempt a) {
        var subscription = a.breakpointObservation;
        a.breakpointObservation = null;
        a.watchedSources = Set.of();
        if (subscription == null) return;
        try {
            subscription.close();
        } catch (Exception ignored) {
            // The attempt identity invalidates any queued notification.
        }
    }

    private java.util.List<DebugBreakpointBinding> reconcileBreakpoints(
            Attempt a,
            RuntimeConnection connection,
            java.util.List<p.studio.api.project.ProjectLocalStudioState.CodeBreakpoint> desired,
            long version) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        for (; ; ) {
            ExecutionState current;
            synchronized (monitor) {
                if (attempt != a
                        || a.connection != connection
                        || a.stopping
                        || closed
                        || version != a.breakpointUpdateVersion) return null;
                current = session.snapshot().state();
            }
            if (current != ExecutionState.PAUSING && current != ExecutionState.RESUMING) {
                try {
                    return BreakpointBinder.synchronize(
                            project,
                            a.runId,
                            a.capture,
                            desired,
                            connection,
                            runtime,
                            () -> a.stopping || closed);
                } catch (RuntimeException failure) {
                    Throwable why = cause(failure);
                    String detail = why.getMessage();
                    if (!(why instanceof IllegalStateException)
                            || !("stale_epoch".equals(detail)
                                    || "Stale debug response".equals(detail))) throw failure;
                }
            }
            if (System.nanoTime() >= deadline)
                throw new IllegalStateException("Breakpoint synchronization timed out");
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancellationException("Breakpoint synchronization interrupted");
            }
        }
    }

    @Override
    public CompletionStage<DebugInspection.Frames> debugFrames(int start, int count) {
        synchronized (monitor) {
            checkDebugPage(start, count);
            Attempt a = pausedDebugAttempt();
            var connection = a.connection;
            var token = a.inspection.token();
            return connection
                    .debugFrames(start, count)
                    .thenApplyAsync(bytes -> {
                        var result = DebugInspectionDecoder.frames(bytes, start, count);
                        synchronized (monitor) {
                            if (attempt != a
                                    || a.connection != connection
                                    || !a.inspection.isCurrent(token))
                                throw new CancellationException("Stale inspection");
                        }
                        var frames =
                                result.values().stream()
                                        .map(frame -> {
                                            if (frame.span() == null) return frame;
                                            var span = frame.span();
                                            var diagnostic =
                                                    new RuntimeDiagnostic(
                                                            a.runId,
                                                            a.capture.programSha256(),
                                                            "debug.position",
                                                            "",
                                                            frame.pc(),
                                                            null,
                                                            null,
                                                            new RuntimeDiagnostic.Span(
                                                                    span.fileId(),
                                                                    span.start(),
                                                                    span.end()),
                                                            false,
                                                            java.util.Map.of());
                                            var excerpt =
                                                    ExecutionExcerpts.resolveDebug(
                                                                    diagnostic, a.capture)
                                                            .excerpt();
                                            return new DebugInspection.Frame(
                                                    frame.index(),
                                                    frame.function(),
                                                    frame.name(),
                                                    frame.nameTruncated(),
                                                    frame.pc(),
                                                    frame.slots(),
                                                    frame.span(),
                                                    excerpt);
                                        })
                                        .toList();
                        synchronized (monitor) {
                            if (attempt != a
                                    || a.connection != connection
                                    || !a.inspection.isCurrent(token))
                                throw new CancellationException("Stale inspection");
                            if (a.framesPause != token.pause()) {
                                a.debugFrames.clear();
                                a.framesPause = token.pause();
                            }
                            a.frameDepth = result.total();
                            for (var frame : frames) a.debugFrames.put(frame.index(), frame);
                        }
                        return new DebugInspection.Frames(
                                result.start(),
                                result.requested(),
                                result.limit(),
                                result.total(),
                                frames);
                    });
        }
    }

    @Override
    public CompletionStage<p.studio.api.execution.CameraObservation> cameraObservation() {
        synchronized (monitor) {
            Attempt current = attempt;
            if (current == null || current.connection == null || current.stopping)
                return CompletableFuture.failedFuture(
                        new IllegalStateException("No active Play session"));
            var connection = current.connection;
            return connection
                    .cameraObservation()
                    .thenApply(value -> {
                        synchronized (monitor) {
                            if (attempt != current
                                    || current.connection != connection
                                    || current.stopping)
                                throw new CancellationException("Stale camera observation");
                        }
                        return value;
                    });
        }
    }

    @Override
    public CompletionStage<DebugInspection.Memory> debugMemory(
            boolean globals, int start, int count) {
        synchronized (monitor) {
            checkDebugPage(start, count);
            Attempt a = pausedDebugAttempt();
            var connection = a.connection;
            var token = a.inspection.token();
            long frame = a.selectedFrame;
            var request =
                    globals
                            ? connection.debugGlobals(start, count)
                            : connection.debugLocals(frame, start, count);
            return request.thenApplyAsync(bytes -> {
                var result = DebugInspectionDecoder.memory(bytes, globals, frame, start, count);
                synchronized (monitor) {
                    if (attempt != a
                            || a.connection != connection
                            || !a.inspection.isCurrent(token))
                        throw new CancellationException("Stale inspection");
                    var named =
                            DebugVariableNames.apply(
                                    result,
                                    a.capture,
                                    a.framesPause == token.pause()
                                            ? a.debugFrames.get(frame)
                                            : null);
                    if (!token.equals(a.editableToken)) {
                        a.editableLocals.clear();
                        a.editableGlobals.clear();
                        a.editableToken = token;
                    }
                    var allowed = globals ? a.editableGlobals : a.editableLocals;
                    for (int i = 0; i < named.values().size(); i++)
                        allowed.put(start + i, named.values().get(i));
                    return named;
                }
            });
        }
    }

    @Override
    public boolean supportsDebugWrite() {
        synchronized (monitor) {
            try {
                return pausedDebugAttempt().connection.supportsDebugWrite();
            } catch (IllegalStateException unavailable) {
                return false;
            }
        }
    }

    @Override
    public CompletionStage<Void> writeDebugMemory(
            boolean globals, int slot, String type, String value) {
        synchronized (monitor) {
            Attempt a = pausedDebugAttempt();
            var connection = a.connection;
            var token = a.inspection.token();
            long frame = a.selectedFrame;
            var observed = (globals ? a.editableGlobals : a.editableLocals).get(slot);
            if (!connection.supportsDebugWrite()
                    || !token.equals(a.editableToken)
                    || observed == null
                    || !observed.editable()
                    || !observed.type().equals(type))
                throw new IllegalStateException("Slot is not editable in this frame");
            var request = connection.debugWrite(!globals, globals ? 0 : frame, slot, type, value);
            a.inspection.selectFrame();
            a.editableToken = null;
            a.editableLocals.clear();
            a.editableGlobals.clear();
            var writeToken = a.inspection.token();
            return request.thenApplyAsync(bytes -> {
                DebugInspectionDecoder.written(bytes, !globals, globals ? 0 : frame, slot);
                synchronized (monitor) {
                    if (attempt != a
                            || a.connection != connection
                            || !a.inspection.isCurrent(writeToken))
                        throw new CancellationException("Stale debug write");
                }
                return null;
            });
        }
    }

    private Attempt pausedDebugAttempt() {
        Attempt a = attempt;
        if (!options.debug()
                || a == null
                || a.connection == null
                || a.stopping
                || session.snapshot().state() != ExecutionState.PAUSED)
            throw new IllegalStateException("No paused debug session");
        return a;
    }

    private static void checkDebugPage(int start, int count) {
        if (start < 0 || count < 1 || count > 128)
            throw new IllegalArgumentException("Invalid debug page");
    }

    private void debugStopped(
            Attempt a, RuntimeConnection connection, RuntimeConnection.DebugStop stop) {
        synchronized (monitor) {
            if (attempt != a || a.connection != connection || a.stopping || closed) return;
            if (a.stepping
                    && a.lineStep != null
                    && a.stepOrigin != null
                    && stop.reason() == RuntimeConnection.DebugStopReason.SOURCE_COMPLETE
                    && a.sameLineSteps++ < 1024) {
                long generation = a.stepGeneration;
                connection
                        .debugFrames(0, 1)
                        .whenCompleteAsync((bytes, error) -> {
                            synchronized (monitor) {
                                if (attempt != a
                                        || a.connection != connection
                                        || a.stopping
                                        || closed
                                        || !a.stepping
                                        || a.stepGeneration != generation) return;
                                try {
                                    if (error == null) {
                                        var page = DebugInspectionDecoder.frames(bytes, 0, 1);
                                        var frame =
                                                page.values().isEmpty()
                                                        ? null
                                                        : page.values().getFirst();
                                        if (frame != null
                                                && frame.span() != null
                                                && page.total() == a.frameDepth) {
                                            var span = frame.span();
                                            var diagnostic =
                                                    new RuntimeDiagnostic(
                                                            a.runId,
                                                            a.capture.programSha256(),
                                                            "debug.position",
                                                            "",
                                                            frame.pc(),
                                                            null,
                                                            null,
                                                            new RuntimeDiagnostic.Span(
                                                                    span.fileId(),
                                                                    span.start(),
                                                                    span.end()),
                                                            false,
                                                            java.util.Map.of());
                                            var location =
                                                    ExecutionExcerpts.resolveDebug(
                                                                    diagnostic, a.capture)
                                                            .excerpt();
                                            if (location != null
                                                    && "available".equals(location.availability())
                                                    && location.source() != null
                                                    && a.stepOrigin.source() != null
                                                    && location.source().fileId()
                                                            == a.stepOrigin.source().fileId()
                                                    && location.line() == a.stepOrigin.line()) {
                                                connection
                                                        .debugStepSource(a.lineStep)
                                                        .whenComplete((ignored, failure) -> {
                                                            synchronized (monitor) {
                                                                if (failure != null
                                                                        && a.stepping
                                                                        && a.stepGeneration
                                                                                == generation)
                                                                    debugStopped(
                                                                            a,
                                                                            connection,
                                                                            new RuntimeConnection
                                                                                    .DebugStop(
                                                                                    stop.epoch(),
                                                                                    stop.pc(),
                                                                                    RuntimeConnection
                                                                                            .DebugStopReason
                                                                                            .STEP_FAILED));
                                                            }
                                                        });
                                                return;
                                            }
                                        }
                                    }
                                } catch (RuntimeException ignored) {
                                    /* Expose the available stop when source resolution fails. */
                                }
                                finishDebugStop(a, stop);
                            }
                        });
                return;
            }
            finishDebugStop(a, stop);
        }
    }

    private void finishDebugStop(Attempt a, RuntimeConnection.DebugStop stop) {
        boolean wasStepping = a.stepping;
        a.stepping = false;
        a.stepGeneration++;
        a.lineStep = null;
        a.stepOrigin = null;
        a.breakpointStopped = true;
        a.lastBreakpointPc =
                stop.reason() == RuntimeConnection.DebugStopReason.BREAKPOINT ? stop.pc() : -1;
        a.selectedFrame = 0;
        if (a.lastBreakpointPc >= 0) session.markBreakpointHit(a.runId, a.lastBreakpointPc);
        else session.clearBreakpointHit(a.runId);
        if (stop.reason() == RuntimeConnection.DebugStopReason.STEP_FAILED)
            log("Debug step could not reach a mapped stopping point.");
        if (session.snapshot().state() == ExecutionState.RUNNING
                || wasStepping && session.snapshot().state() == ExecutionState.RESUMING) {
            a.inspection.paused();
            session.transitionToPaused();
        }
    }

    @Override
    public OperationHandle<ExecutionSnapshot> stepFrame() {
        return requestStep(null);
    }

    @Override
    public OperationHandle<ExecutionSnapshot> stepSource(DebugInspection.Step step) {
        return requestStep(java.util.Objects.requireNonNull(step));
    }

    private OperationHandle<ExecutionSnapshot> requestStep(DebugInspection.Step step) {
        synchronized (monitor) {
            Attempt a = pausedDebugAttempt();
            var connection = a.connection;
            long previousPc = a.lastBreakpointPc;
            var top = a.framesPause == a.inspection.token().pause() ? a.debugFrames.get(0L) : null;
            a.lineStep = step;
            a.stepOrigin = top == null ? null : top.source();
            a.sameLineSteps = 0;
            a.stepGeneration++;
            a.stepping = true;
            a.breakpointStopped = false;
            a.lastBreakpointPc = -1;
            a.inspection.invalidate();
            session.clearBreakpointHit(a.runId);
            session.transitionToResuming();
            try {
                return operations.submit(
                        step == null ? "Advance frame" : "Step source",
                        () -> {
                            try {
                                (step == null
                                                ? connection.debugStepFrame()
                                                : connection.debugStepSource(step))
                                        .join();
                            } catch (Throwable failure) {
                                synchronized (monitor) {
                                    if (attempt == a
                                            && a.connection == connection
                                            && !a.stopping
                                            && a.stepping) {
                                        a.stepping = false;
                                        a.selectedFrame = 0;
                                        a.lastBreakpointPc = previousPc;
                                        a.inspection.paused();
                                        if (previousPc >= 0)
                                            session.markBreakpointHit(a.runId, previousPc);
                                        session.transitionToPaused();
                                    }
                                }
                                throw new CompletionException(cause(failure));
                            }
                            return session.snapshot();
                        });
            } catch (RuntimeException failure) {
                a.stepping = false;
                a.selectedFrame = 0;
                a.lastBreakpointPc = previousPc;
                a.inspection.paused();
                if (previousPc >= 0) session.markBreakpointHit(a.runId, previousPc);
                session.transitionToPaused();
                throw failure;
            }
        }
    }

    @Override
    public OperationHandle<ExecutionSnapshot> resume() {
        return changePause(false);
    }

    private OperationHandle<ExecutionSnapshot> changePause(boolean pause) {
        synchronized (monitor) {
            Attempt a = attempt;
            if (a == null || a.released || a.stopping)
                throw new IllegalStateException("No controllable runtime");
            if (pause
                    && (session.snapshot().state() == ExecutionState.PREPARING
                            || session.snapshot().state() == ExecutionState.CONNECTING)) {
                a.pauseOnReady = true;
                return operations.submit("Pause on ready", session::snapshot);
            }
            ExecutionState expected = pause ? ExecutionState.RUNNING : ExecutionState.PAUSED;
            if (session.snapshot().state() != expected)
                throw new IllegalStateException("Invalid pause/resume state");
            RuntimeConnection connection = a.connection;
            if (pause) session.transitionToPausing();
            else {
                a.inspection.invalidate();
                a.breakpointStopped = false;
                session.clearBreakpointHit(a.runId);
                session.transitionToResuming();
            }
            return operations.submit(
                    pause ? "Pause" : "Resume",
                    () -> {
                        try {
                            (pause ? connection.pause() : connection.resume()).join();
                            synchronized (monitor) {
                                if (attempt == a && a.connection == connection && !a.stopping) {
                                    if (pause || a.breakpointStopped) {
                                        a.selectedFrame = 0;
                                        a.inspection.paused();
                                        session.transitionToPaused();
                                    } else {
                                        a.lastBreakpointPc = -1;
                                        session.transitionToRunning();
                                    }
                                }
                            }
                        } catch (Throwable failure) {
                            synchronized (monitor) {
                                if (attempt == a && a.connection == connection && !a.stopping) {
                                    log("Runtime control failed: " + message(cause(failure)));
                                    if (pause) session.transitionToRunning();
                                    else {
                                        a.selectedFrame = 0;
                                        a.inspection.paused();
                                        if (a.lastBreakpointPc >= 0)
                                            session.markBreakpointHit(a.runId, a.lastBreakpointPc);
                                        session.transitionToPaused();
                                    }
                                }
                            }
                            throw new CompletionException(cause(failure));
                        }
                        return session.snapshot();
                    });
        }
    }

    @Override
    public void stop() {
        stopAsync();
    }

    @Override
    public CompletionStage<Void> stopAsync() {
        synchronized (monitor) {
            return attempt == null ? CompletableFuture.completedFuture(null) : stopAttempt(attempt);
        }
    }

    private CompletableFuture<Void> stopAttempt(Attempt a) {
        synchronized (monitor) {
            if (a.released) return CompletableFuture.completedFuture(null);
            if (a.stop != null) return a.stop;
            a.stopping = true;
            a.inspection.invalidate();
            a.stop = new CompletableFuture<>();
            CompletableFuture<Void> result = a.stop;
            if (a.preparation != null) a.preparation.cancel();
            if (a.play != null && !a.play.termination().toCompletableFuture().isDone())
                a.play.cancel();
            if (attempt == a && active(session.snapshot().state())) session.transitionToStopping();
            try {
                operations.submit(
                        "Stop runtime",
                        () -> {
                            try {
                                if (a.play != null)
                                    try {
                                        a.play.termination().toCompletableFuture().join();
                                    } catch (CompletionException | CancellationException ignored) {
                                    }
                                RuntimeConnection connection = a.connection;
                                if (connection != null) {
                                    connection.stopAsync().join();
                                    exited(a, connection, connection.completion().join(), null);
                                }
                                synchronized (monitor) {
                                    if (a.connection == null) {
                                        stoppedWithoutProcess(a);
                                        release(a);
                                    }
                                }
                                result.complete(null);
                            } catch (Throwable failure) {
                                Throwable why = cause(failure);
                                synchronized (monitor) {
                                    if (attempt == a
                                            && why instanceof RuntimeStopRefusedException) {
                                        a.stopping = false;
                                        a.stop = null;
                                        a.selectedFrame = 0;
                                        a.inspection.paused();
                                        session.transitionToPaused();
                                    } else if (attempt == a && !a.released) {
                                        session.transitionToRuntimeFailed();
                                    }
                                    log("Stop failed: " + message(why));
                                }
                                result.completeExceptionally(why);
                            }
                            return null;
                        });
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
            return result;
        }
    }

    private void exited(Attempt a, RuntimeConnection connection, Integer code, Throwable failure) {
        synchronized (monitor) {
            if (a.connection != connection) return;
            a.connection = null;
            a.inspection.invalidate();
            if (attempt == a) {
                if (a.startFailed) {
                    /* Preserve the failed startup even if cleanup exits cleanly. */
                } else if (failure == null && code != null && code == 0)
                    session.transitionToStopped();
                else {
                    String detail = failure == null ? "exit " + code : message(cause(failure));
                    session.recordDiagnostic(
                            RuntimeDiagnostic.failure(a.runId, "connection", detail));
                    log("Runtime ended: " + detail);
                    session.transitionToRuntimeFailed();
                }
            }
            if (a.play == null || a.play.termination().toCompletableFuture().isDone()) release(a);
            else a.play.termination().whenComplete((v, f) -> release(a));
        }
    }

    private void stoppedWithoutProcess(Attempt a) {
        synchronized (monitor) {
            if (attempt == a && active(session.snapshot().state())) session.transitionToStopped();
        }
    }

    private void release(Attempt a) {
        synchronized (monitor) {
            if (!a.released) {
                a.released = true;
                closeBreakpointObservation(a);
                a.lease.close();
            }
        }
    }

    @Override
    public ExecutionFrame acquireLatestFrame() {
        synchronized (monitor) {
            return attempt == null || attempt.connection == null
                    ? null
                    : attempt.connection.acquireLatestFrame();
        }
    }

    @Override
    public GameplayTimingSummary gameplayTimingSummary() {
        synchronized (monitor) {
            return attempt == null || attempt.connection == null
                    ? null
                    : attempt.connection.gameplayTimingSummary();
        }
    }

    @Override
    public boolean ownsExecution() {
        synchronized (monitor) {
            return attempt != null && !attempt.released;
        }
    }

    @Override
    public void input(ExecutionInput input) {
        synchronized (monitor) {
            if (attempt != null
                    && attempt.connection != null
                    && session.snapshot().state() == ExecutionState.RUNNING)
                attempt.connection.input(input);
        }
    }

    @Override
    public void close() {
        synchronized (monitor) {
            closed = true;
        }
        stop();
    }

    private void log(String text) {
        session.appendRuntimeLog(ExecutionLogSeverity.ERROR, text);
    }

    private static boolean active(ExecutionState state) {
        return switch (state) {
            case PREPARING, CONNECTING, RUNNING, PAUSING, PAUSED, RESUMING, STOPPING -> true;
            default -> false;
        };
    }

    private static Throwable cause(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException)
                && failure.getCause() != null) failure = failure.getCause();
        return failure;
    }

    private static String message(Throwable failure) {
        return failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : failure.getMessage();
    }
}
