package p.studio.core.execution;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import p.studio.api.execution.ExecutionController;
import p.studio.api.execution.ExecutionLogSeverity;
import p.studio.api.execution.ExecutionSession;
import p.studio.api.execution.ExecutionSnapshot;
import p.studio.api.execution.ExecutionState;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.operation.OperationHandle;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.api.shipper.Shipper;
import p.studio.api.shipper.ShipperPrepareResult;
import p.studio.core.runtime.RuntimeConnection;
import p.studio.core.runtime.RuntimeGateway;

final class PlayStopExecutionController implements ExecutionController {
    private final Object monitor = new Object();
    private final ProjectReference project;
    private final ProjectLocalStudioSetup setup;
    private final ExecutionSession session;
    private final Shipper shipper;
    private final RuntimeGateway runtime;
    private final OperationExecutor operations;
    private RuntimeConnection connection;
    private OperationHandle<ExecutionSnapshot> activeOperation;
    private OperationHandle<ShipperPrepareResult> preparationOperation;
    private boolean stopRequested;
    private final p.studio.api.automation.ProjectAccess access;
    private p.studio.api.automation.ManualLease manualLease;

    PlayStopExecutionController(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            ExecutionSession session,
            Shipper shipper,
            RuntimeGateway runtime,
            OperationExecutor operations) {
        this(
                project,
                setup,
                session,
                shipper,
                runtime,
                operations,
                new p.studio.core.project.ProjectAccessRegistry());
    }

    PlayStopExecutionController(
            ProjectReference project,
            ProjectLocalStudioSetup setup,
            ExecutionSession session,
            Shipper shipper,
            RuntimeGateway runtime,
            OperationExecutor operations,
            p.studio.api.automation.ProjectAccess access) {
        this.project = Objects.requireNonNull(project, "project");
        this.setup = Objects.requireNonNull(setup, "setup");
        this.session = Objects.requireNonNull(session, "session");
        this.shipper = Objects.requireNonNull(shipper, "shipper");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.access = Objects.requireNonNull(access);
    }

    @Override
    public OperationHandle<ExecutionSnapshot> play() {
        synchronized (monitor) {
            if (isBusy(session.snapshot().state()) && activeOperation != null) {
                return activeOperation;
            }
            if (manualLease != null)
                throw new p.studio.api.automation.ControlDeniedException(
                        p.studio.api.automation.ControlResult.Status.BUSY);
            manualLease = access.enterExecution(project.rootPath());
            manualLease.onProjectClose(this::stop);
            stopRequested = false;
            session.beginPreparationCycle();
            try {
                activeOperation = operations.submit("Run " + project.name(), this::runPlay);
            } catch (RuntimeException failure) {
                releaseManual();
                throw failure;
            }
            activeOperation
                    .termination()
                    .whenComplete((v, f) -> {
                        synchronized (monitor) {
                            if (!isBusy(session.snapshot().state()) || stopRequested)
                                releaseManual();
                        }
                    });
            return activeOperation;
        }
    }

    @Override
    public void stop() {
        final ExecutionState state = session.snapshot().state();
        final RuntimeConnection active;
        final OperationHandle<ShipperPrepareResult> preparation;
        final OperationHandle<ExecutionSnapshot> execution;
        synchronized (monitor) {
            stopRequested = true;
            active = connection;
            connection = null;
            preparation = preparationOperation;
            preparationOperation = null;
            execution = activeOperation;
        }
        if (execution != null) execution.cancel();
        if (preparation != null) preparation.cancel();
        if (active != null) active.close();
        if (state == ExecutionState.PREPARING
                || state == ExecutionState.CONNECTING
                || state == ExecutionState.RUNNING) {
            session.transitionToStopped();
        }
        if (execution == null || execution.termination().toCompletableFuture().isDone())
            releaseManual();
    }

    @Override
    public void close() {
        stop();
    }

    private ExecutionSnapshot runPlay() {
        final OperationHandle<ShipperPrepareResult> preparation =
                access.prepareExecution(
                        project.rootPath(),
                        () -> shipper.prepare(project, session::appendShipperLog));
        synchronized (monitor) {
            preparationOperation = preparation;
            if (stopRequested) {
                preparation.cancel();
                return session.snapshot();
            }
        }
        final ShipperPrepareResult prepared;
        try {
            prepared = preparation.completion().toCompletableFuture().join();
        } catch (CancellationException failure) {
            return session.snapshot();
        } catch (CompletionException failure) {
            if (stopRequested) {
                return session.snapshot();
            }
            session.appendRuntimeLog(
                    ExecutionLogSeverity.ERROR,
                    "Preparation failed: "
                            + message(failure.getCause() == null ? failure : failure.getCause()));
            session.transitionToPrepareFailed();
            return session.snapshot();
        } finally {
            synchronized (monitor) {
                if (preparationOperation == preparation) {
                    preparationOperation = null;
                }
            }
        }
        if (!prepared.success()) {
            session.transitionToPrepareFailed();
            return session.snapshot();
        }
        synchronized (monitor) {
            if (stopRequested) return session.snapshot();
        }
        session.transitionToConnecting();
        try {
            final RuntimeConnection started =
                    runtime.start(project, setup, session::appendRuntimeLog);
            synchronized (monitor) {
                if (stopRequested) {
                    started.close();
                    session.transitionToStopped();
                    return session.snapshot();
                }
                connection = started;
            }
            session.transitionToRunning();
            started.completion()
                    .whenComplete((exitCode, failure) -> handleExit(started, exitCode, failure));
        } catch (Exception failure) {
            session.appendRuntimeLog(
                    ExecutionLogSeverity.ERROR, "Runtime startup failed: " + message(failure));
            session.transitionToRuntimeFailed();
        }
        return session.snapshot();
    }

    private void handleExit(RuntimeConnection started, Integer exitCode, Throwable failure) {
        final boolean stopped;
        synchronized (monitor) {
            if (connection != started) return;
            connection = null;
            stopped = stopRequested;
            releaseManual();
        }
        if (stopped || session.snapshot().state() == ExecutionState.STOPPED) return;
        if (failure == null && exitCode != null && exitCode == 0) {
            session.appendRuntimeLog(
                    ExecutionLogSeverity.INFO, "Runtime process exited successfully.");
            session.transitionToStopped();
        } else {
            session.appendRuntimeLog(
                    ExecutionLogSeverity.ERROR,
                    failure == null
                            ? "Runtime process exited with code " + exitCode + "."
                            : "Runtime process failed: " + message(failure));
            session.transitionToRuntimeFailed();
        }
    }

    private static boolean isBusy(ExecutionState state) {
        return state == ExecutionState.PREPARING
                || state == ExecutionState.CONNECTING
                || state == ExecutionState.RUNNING;
    }

    private void releaseManual() {
        synchronized (monitor) {
            if (manualLease != null) {
                manualLease.close();
                manualLease = null;
            }
        }
    }

    private static String message(Throwable failure) {
        return failure.getMessage() == null || failure.getMessage().isBlank()
                ? failure.getClass().getSimpleName()
                : failure.getMessage();
    }
}
