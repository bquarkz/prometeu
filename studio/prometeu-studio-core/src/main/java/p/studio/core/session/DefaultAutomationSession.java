package p.studio.core.session;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import p.studio.api.automation.*;
import p.studio.api.operation.*;

/** Project authority is independent of any UI, transport connection or operation result. */
public final class DefaultAutomationSession implements AutomationSession, ExecutionAuthority {
    private final Path root;
    private final OperationExecutor executor;
    private final AutomationConnectionLifecycle connections;
    private AutomationConnectionLifecycle.Publication connection;
    private AutomationConnectionLifecycle.Publication projectConnection;
    private boolean integratedActivity, integratedFinishing;
    private CompletableFuture<Void> publicationIdle = CompletableFuture.completedFuture(null);
    private CompletableFuture<Void> handoffSaveIdle = CompletableFuture.completedFuture(null);
    private final List<Consumer<AutomationSnapshot>> listeners = new CopyOnWriteArrayList<>();
    private final List<java.util.function.Supplier<CompletionStage<Void>>> projectShutdown =
            new CopyOnWriteArrayList<>();

    @Override
    public OperationSubscription registerProjectShutdown(
            java.util.function.Supplier<CompletionStage<Void>> shutdown) {
        projectShutdown.add(Objects.requireNonNull(shutdown));
        return () -> projectShutdown.remove(shutdown);
    }

    private final List<DocumentHandoff> documents = new CopyOnWriteArrayList<>();
    private final Deque<String> calls = new ArrayDeque<>();
    private ControlState state = ControlState.MANUAL;
    private TaskIdentity task;
    private TaskIdentity integratedTask;
    private int manualOperations;
    private boolean executionOwned;
    private final ThreadLocal<Boolean> executionPreparation = ThreadLocal.withInitial(() -> false);
    private boolean handoffPending, closed, busy, stale;
    private long generation;
    private OperationHandle<AutomationOutcome> active;
    private ManagedHeadlessSession runtime;
    private CanonicalCapture capture;
    private List<String> diagnostics = List.of();
    private Map<String, Object> diagnosticResult = Map.of();
    private ControlObservation.Cleanup cleanupState = ControlObservation.Cleanup.NOT_REQUIRED;
    private AutomationFailure cleanupFailure;
    private RuntimeObservation lastRuntimeObservation = RuntimeObservation.absent();
    private RuntimeObservation operationObservation;
    private CompletableFuture<ControlResult> returning;
    private CompletableFuture<ControlResult> closingProject;
    private final List<Runnable> manualCancellation = new ArrayList<>();
    private final List<Runnable> taskCleanup = new ArrayList<>();

    @Override
    public synchronized void onTaskEnd(TaskIdentity identity, Runnable cleanup) {
        requireTask(identity);
        taskCleanup.add(Objects.requireNonNull(cleanup));
    }

    private CompletableFuture<Void> manualIdle = CompletableFuture.completedFuture(null);

    public DefaultAutomationSession(Path root, OperationExecutor executor) {
        this(root, executor, AutomationConnectionLifecycle.none());
    }

    public DefaultAutomationSession(
            Path root, OperationExecutor executor, AutomationConnectionLifecycle connections) {
        this.root = root.toAbsolutePath().normalize();
        this.executor = Objects.requireNonNull(executor);
        this.connections = Objects.requireNonNull(connections);
    }

    synchronized long documentPreparationGeneration() {
        return closed || state != ControlState.MANUAL || handoffPending ? -1 : generation;
    }

    public synchronized ManualLease enterManual() {
        return enterManual(false);
    }

    private ManualLease enterManual(boolean executionAdmission) {
        if (closed) throw new ControlDeniedException(ControlResult.Status.CLOSED);
        if (state != ControlState.MANUAL || handoffPending)
            throw new ControlDeniedException(ControlResult.Status.BUSY);
        if (executionOwned && !executionAdmission && !executionPreparation.get())
            throw new ControlDeniedException(ControlResult.Status.BUSY);
        if (manualOperations++ == 0) manualIdle = new CompletableFuture<>();
        stale = capture != null;
        publish();
        return new ManualLease() {
            private boolean released;
            private Runnable cancellation;

            @Override
            public void onProjectClose(Runnable action) {
                boolean cancel;
                synchronized (DefaultAutomationSession.this) {
                    if (released) return;
                    cancellation = action;
                    manualCancellation.add(action);
                    cancel = closed;
                }
                if (cancel) action.run();
            }

            @Override
            public void close() {
                final CompletableFuture<Void> idle;
                synchronized (DefaultAutomationSession.this) {
                    if (released) return;
                    released = true;
                    manualCancellation.remove(cancellation);
                    idle = --manualOperations == 0 ? manualIdle : null;
                    publish();
                }
                if (idle != null) idle.complete(null);
            }
        };
    }

    /** One exclusive interactive owner; its preparation may temporarily enter the manual lane. */
    public synchronized ManualLease enterExecution() {
        if (executionOwned || manualOperations != 0 || runtime != null)
            throw new ControlDeniedException(ControlResult.Status.BUSY);
        executionOwned = true;
        final ManualLease lease;
        try {
            lease = enterManual(true);
        } catch (RuntimeException failure) {
            executionOwned = false;
            throw failure;
        }
        return new ManualLease() {
            private boolean released;

            @Override
            public void onProjectClose(Runnable action) {
                lease.onProjectClose(action);
            }

            @Override
            public void close() {
                synchronized (DefaultAutomationSession.this) {
                    if (released) return;
                    released = true;
                }
                // Retain execution ownership while the nested manual lease is released.
                lease.close();
                synchronized (DefaultAutomationSession.this) {
                    executionOwned = false;
                    publish();
                }
            }
        };
    }

    public boolean preparingExecution() {
        return executionPreparation.get();
    }

    public <T> T prepareExecution(java.util.function.Supplier<T> work) {
        boolean prior = executionPreparation.get();
        synchronized (this) {
            if (!executionOwned || closed)
                throw new ControlDeniedException(ControlResult.Status.BUSY);
        }
        executionPreparation.set(true);
        try {
            return work.get();
        } finally {
            if (prior) executionPreparation.set(true);
            else executionPreparation.remove();
        }
    }

    public <T> T callExecutionPreparation(java.util.concurrent.Callable<T> work) throws Exception {
        boolean prior = executionPreparation.get();
        synchronized (this) {
            if (!executionOwned || closed)
                throw new ControlDeniedException(ControlResult.Status.BUSY);
        }
        executionPreparation.set(true);
        try {
            return work.call();
        } finally {
            if (prior) executionPreparation.set(true);
            else executionPreparation.remove();
        }
    }

    @Override
    public synchronized AutomationSnapshot snapshot() {
        return new AutomationSnapshot(
                root,
                state,
                handoffPending,
                closed,
                manualOperations,
                task,
                active == null ? null : active.snapshot(),
                capture,
                stale,
                diagnostics,
                List.copyOf(calls),
                diagnosticResult,
                (runtime == null ? lastRuntimeObservation : runtime.observation())
                        .withContext(
                                p.studio.api.values.ValueMaps.fields(
                                        "projectRoot",
                                        root.toString(),
                                        "taskId",
                                        task == null ? null : task.value())),
                controlObservation(),
                operationObservation);
    }

    @Override
    public synchronized boolean runtimeAttached() {
        return runtime != null;
    }

    private ControlObservation controlObservation() {
        return new ControlObservation(state, cleanupState, task == null, closed, cleanupFailure);
    }

    @Override
    public OperationSubscription subscribe(Consumer<AutomationSnapshot> listener) {
        listeners.add(listener);
        notifyListener(listener, snapshot());
        return () -> listeners.remove(listener);
    }

    @Override
    public OperationSubscription registerDocuments(DocumentHandoff participant) {
        documents.add(Objects.requireNonNull(participant));
        return () -> {
            if (documents.remove(participant)) participant.close();
        };
    }

    @Override
    public ControlResult prepareIntegratedServices() {
        return openProjectConnection();
    }

    /** Publishes authenticated project access without creating task/editing authority. */
    public synchronized ControlResult openProjectConnection() {
        if (closed) return ControlResult.of(ControlResult.Status.CLOSED, "Project closed");
        if (projectConnection != null) return ControlResult.of(ControlResult.Status.GRANTED, "");
        AutomationConnectionLifecycle.Publication publication = null;
        try {
            publication = connections.prepare(root);
            publication.publish();
            publication.activate();
            projectConnection = publication;
            record("project connection ready");
            return ControlResult.of(ControlResult.Status.GRANTED, "");
        } catch (Exception failure) {
            if (publication != null) {
                publication.invalidate();
                try {
                    publication.close();
                } catch (Exception ignored) {
                }
            }
            return ControlResult.of(
                    ControlResult.Status.CONNECTION_FAILED,
                    "Project MCP connection could not be prepared");
        }
    }

    @Override
    public CompletionStage<ControlResult> beginIntegratedActivity() {
        final long attempt;
        final List<DocumentHandoff> participants;
        synchronized (this) {
            if (closed) return result(ControlResult.Status.CLOSED, "Project closed");
            if (projectConnection == null)
                return result(
                        ControlResult.Status.CONNECTION_FAILED,
                        "Project MCP connection is not ready; reopen the project");
            if (state != ControlState.MANUAL
                    || handoffPending
                    || manualOperations != 0
                    || executionOwned
                    || runtime != null)
                return result(
                        ControlResult.Status.BUSY,
                        "Finish manual work or Play before sending to the AI");
            handoffPending = true;
            attempt = ++generation;
            participants = List.copyOf(documents);
            publish();
        }
        CompletableFuture<Boolean> dirty = CompletableFuture.completedFuture(false);
        for (var participant : participants)
            dirty =
                    dirty.thenCompose(found ->
                                    participant
                                            .hasUnsavedChanges()
                                            .thenApply(value -> found || value))
                            .toCompletableFuture();
        return dirty.handle((unsaved, failure) -> {
            synchronized (this) {
                if (closed || generation != attempt)
                    return ControlResult.of(
                            ControlResult.Status.CLOSED, "Activity admission invalidated");
                handoffPending = false;
                if (failure != null) {
                    publish();
                    return ControlResult.of(
                            ControlResult.Status.SAVE_FAILED, "Could not check unsaved documents");
                }
                if (unsaved) {
                    publish();
                    return ControlResult.of(
                            ControlResult.Status.DIRTY_DOCUMENTS,
                            "Save or cancel unsaved edits before sending to the AI");
                }
                integratedActivity = true;
                integratedFinishing = false;
                state = ControlState.AGENT_WORKING;
                task = integratedTask = new TaskIdentity(root, UUID.randomUUID().toString());
                record("integrated activity start");
                publish();
                return new ControlResult(
                        ControlResult.Status.ACQUIRED, task, "", controlObservation());
            }
        });
    }

    @Override
    public void requestIntegratedCancellation() {
        requestIntegratedCancellation(null);
    }

    @Override
    public void requestIntegratedCancellation(TaskIdentity activity) {
        final OperationHandle<AutomationOutcome> operation;
        synchronized (this) {
            if (!integratedActivity || closed || (activity != null && !activity.equals(task)))
                return;
            integratedFinishing = true;
            operation = active;
            publish();
        }
        if (operation != null) operation.cancel();
    }

    @Override
    public CompletionStage<ControlResult> finishIntegratedActivity(boolean cancel) {
        return finishIntegratedActivity(null, cancel);
    }

    @Override
    public CompletionStage<ControlResult> finishIntegratedActivity(
            TaskIdentity activity, boolean cancel) {
        final CompletionStage<Void> stopped;
        final long attempt;
        synchronized (this) {
            if (closed && closingProject != null) return closingProject;
            if (activity != null && !activity.equals(integratedTask))
                return result(ControlResult.Status.RETURNED, "");
            if (state == ControlState.RETURNING_CONTROL) {
                if (returning != null && !returning.isDone()) return returning;
                stopped = CompletableFuture.completedFuture(null);
            } else {
                if (!integratedActivity) return result(ControlResult.Status.RETURNED, "");
                integratedFinishing = true;
                record(cancel ? "integrated activity cancel" : "integrated activity finishing");
                publish();
                stopped =
                        cancel || active == null
                                ? CompletableFuture.completedFuture(null)
                                : active.termination();
            }
            attempt = generation;
        }
        return stopped.thenCompose(ignored -> beginReturn(false, null, false, false, attempt));
    }

    @Override
    public CompletionStage<ControlResult> grant(boolean save) {
        final long attempt;
        final List<DocumentHandoff> participants;
        final CompletableFuture<Void> saving;
        synchronized (this) {
            if (closed) return result(ControlResult.Status.CLOSED, "Project closed");
            if (state != ControlState.MANUAL
                    || handoffPending
                    || manualOperations != 0
                    || executionOwned
                    || runtime != null)
                return result(
                        ControlResult.Status.BUSY,
                        "Manual work or another control transition is active");
            handoffPending = true;
            attempt = ++generation;
            saving = handoffSaveIdle = new CompletableFuture<>();
            participants = List.copyOf(documents);
            publish();
        }
        CompletableFuture<Boolean> dirty = CompletableFuture.completedFuture(false);
        for (var participant : participants)
            dirty =
                    dirty.thenCompose(found ->
                                    participant
                                            .hasUnsavedChanges()
                                            .thenApply(next -> found || next))
                            .toCompletableFuture();
        return dirty.thenCompose(
                        found -> {
                            if (found && !save) return CompletableFuture.completedFuture(false);
                            CompletionStage<Void> saved = CompletableFuture.completedFuture(null);
                            if (found) {
                                for (var participant : participants) {
                                    saved =
                                            saved.thenCompose(v ->
                                                    participant.saveAll(
                                                            () -> handoffInvalidated(attempt)));
                                }
                            }
                            return saved.thenCompose(v -> verifySaved(participants))
                                    .thenApply(v -> true);
                        })
                .whenComplete((saved, failure) -> saving.complete(null))
                .thenCompose(saved ->
                        saved
                                ? CompletableFuture.supplyAsync(() -> publishGrant(attempt))
                                : result(
                                        ControlResult.Status.DIRTY_DOCUMENTS,
                                        "Save all and grant, or cancel"))
                .exceptionally(f -> ControlResult.of(ControlResult.Status.SAVE_FAILED, message(f)))
                .thenApply(outcome -> {
                    synchronized (this) {
                        if (generation != attempt)
                            return ControlResult.of(
                                    ControlResult.Status.CLOSED, "Grant invalidated");
                        handoffPending = false;
                        diagnostics = outcome.success() ? List.of() : List.of(outcome.diagnostic());
                        publish();
                        return outcome.withObservation(controlObservation());
                    }
                });
    }

    private synchronized boolean handoffInvalidated(long attempt) {
        return closed || generation != attempt || !handoffPending;
    }

    private ControlResult publishGrant(long attempt) {
        AutomationConnectionLifecycle.Publication prepared = null;
        boolean committed = false;
        CompletableFuture<Void> publishing = null;
        try {
            synchronized (this) {
                if (closed || generation != attempt)
                    return ControlResult.of(ControlResult.Status.CLOSED, "Grant invalidated");
                if (projectConnection != null) {
                    state = ControlState.WAITING_FOR_AGENT;
                    record("grant");
                    return ControlResult.of(ControlResult.Status.GRANTED, "");
                }
                publishing = publicationIdle = new CompletableFuture<>();
            }
            prepared = connections.prepare(root);
            prepared.publish();
            synchronized (this) {
                if (closed || generation != attempt)
                    return ControlResult.of(ControlResult.Status.CLOSED, "Grant invalidated");
                if (manualOperations != 0)
                    return ControlResult.of(
                            ControlResult.Status.BUSY, "Manual work is still active");
                prepared.activate();
                connection = prepared;
                committed = true;
                state = ControlState.WAITING_FOR_AGENT;
                cleanupState = ControlObservation.Cleanup.NOT_REQUIRED;
                cleanupFailure = null;
                record("grant");
                return ControlResult.of(ControlResult.Status.GRANTED, "");
            }
        } catch (AutomationConnectionLifecycle.OwnershipConflict conflict) {
            return ControlResult.of(
                    ControlResult.Status.CONNECTION_CONFLICT, conflict.getMessage());
        } catch (Exception failure) {
            return ControlResult.of(
                    ControlResult.Status.CONNECTION_FAILED,
                    "Assistant connection could not be published: check project access, installation and publication conflicts.");
        } finally {
            if (!committed && prepared != null) {
                prepared.invalidate();
                try {
                    prepared.close();
                } catch (Exception ignored) {
                    /* Credential is already invalid. */
                }
            }
            if (publishing != null) publishing.complete(null);
        }
    }

    private CompletionStage<Void> verifySaved(List<DocumentHandoff> participants) {
        CompletionStage<Void> check = CompletableFuture.completedFuture(null);
        for (var p : participants)
            check =
                    check.thenCompose(v ->
                            p.hasUnsavedChanges()
                                    .thenAccept(dirty -> {
                                        if (dirty)
                                            throw new IllegalStateException(
                                                    "Document save did not finish successfully");
                                    }));
        return check;
    }

    @Override
    public synchronized ControlResult acquire() {
        if (closed)
            return ControlResult.of(ControlResult.Status.CLOSED, "Project closed")
                    .withObservation(controlObservation());
        if (integratedActivity && state == ControlState.AGENT_WORKING && !integratedFinishing)
            return new ControlResult(ControlResult.Status.ACQUIRED, task, "", controlObservation());
        if (state != ControlState.WAITING_FOR_AGENT || handoffPending)
            return ControlResult.of(ControlResult.Status.NOT_GRANTED, "Human grant required")
                    .withObservation(controlObservation());
        task = new TaskIdentity(root, UUID.randomUUID().toString());
        diagnosticResult = Map.of();
        diagnostics = List.of();
        state = ControlState.AGENT_WORKING;
        record("acquire");
        publish();
        return new ControlResult(ControlResult.Status.ACQUIRED, task, "", controlObservation());
    }

    @Override
    public CompletionStage<ControlResult> release(TaskIdentity identity) {
        synchronized (this) {
            if (integratedActivity && valid(identity)) {
                record("integrated release requested");
                return result(
                        ControlResult.Status.RETURNED,
                        "Studio owns activity finalization; editing remains reserved");
            }
        }
        return beginReturn(false, identity, true);
    }

    @Override
    public CompletionStage<ControlResult> reclaim() {
        synchronized (this) {
            if (integratedActivity)
                return result(ControlResult.Status.BUSY, "Cancel the integrated AI activity first");
        }
        return beginReturn(false, null, false);
    }

    @Override
    public CompletionStage<ControlResult> reclaimDiscardingUnsavedGameData() {
        synchronized (this) {
            if (state != ControlState.RETURNING_CONTROL || returning == null || !returning.isDone())
                return result(
                        ControlResult.Status.BUSY,
                        "First request ordinary reclaim and inspect its result");
        }
        return beginReturn(false, null, false, true);
    }

    @Override
    public CompletionStage<ControlResult> closeAsync() {
        final CompletableFuture<ControlResult> closing;
        final CompletionStage<?> prior;
        synchronized (this) {
            if (closingProject != null && !closingProject.isDone()) return closingProject;
            closing = closingProject = new CompletableFuture<>();
            prior =
                    returning == null || returning.isDone()
                            ? CompletableFuture.completedFuture(null)
                            : returning.handle((result, failure) -> null);
            if (!closed && projectConnection != null) projectConnection.invalidate();
            closed = true;
        }
        for (var participant : List.copyOf(documents)) {
            if (documents.remove(participant)) participant.close();
        }
        prior.thenCompose(ignored -> beginReturn(true, null, false))
                .whenComplete((result, failure) -> {
                    if (failure != null) closing.completeExceptionally(failure);
                    else closing.complete(result);
                });
        return closing;
    }

    private CompletionStage<ControlResult> beginReturn(
            boolean closing, TaskIdentity identity, boolean requireIdentity) {
        return beginReturn(closing, identity, requireIdentity, false);
    }

    private CompletionStage<ControlResult> beginReturn(
            boolean closing,
            TaskIdentity identity,
            boolean requireIdentity,
            boolean discardUnsaved) {
        return beginReturn(closing, identity, requireIdentity, discardUnsaved, null);
    }

    private CompletionStage<ControlResult> beginReturn(
            boolean closing,
            TaskIdentity identity,
            boolean requireIdentity,
            boolean discardUnsaved,
            Long integratedGeneration) {
        final CompletableFuture<ControlResult> result;
        final OperationHandle<AutomationOutcome> operation;
        final ManagedHeadlessSession ownedRuntime;
        final List<Runnable> cancellations;
        final List<DocumentHandoff> participants;
        final CompletableFuture<Void> idle, publisherIdle, saveIdle;
        final List<Runnable> cleanups;
        final AutomationConnectionLifecycle.Publication publication;
        final AutomationConnectionLifecycle.Publication projectPublication;
        synchronized (this) {
            if (requireIdentity && !valid(identity))
                return result(ControlResult.Status.INVALID_TASK, "Task identity is not current");
            if (!closing && closed && closingProject != null) return closingProject;
            if (returning != null && !returning.isDone()) return returning;
            if (integratedGeneration != null && generation != integratedGeneration) {
                return result(ControlResult.Status.RETURNED, "");
            }
            if (!closing && state == ControlState.MANUAL && !handoffPending)
                return result(ControlResult.Status.RETURNED, "");
            state = ControlState.RETURNING_CONTROL;
            task = null;
            generation++;
            handoffPending = false;
            cleanupState = ControlObservation.Cleanup.PENDING;
            cleanupFailure = null;
            record(closing ? "close" : "reclaim");
            stale = capture != null;
            result = returning = new CompletableFuture<>();
            operation = active;
            ownedRuntime = runtime;
            idle = manualIdle;
            publisherIdle = publicationIdle;
            saveIdle = handoffSaveIdle;
            cancellations = closing ? List.copyOf(manualCancellation) : List.of();
            participants = closing ? List.of() : List.copyOf(documents);
            cleanups = List.copyOf(taskCleanup);
            publication = connection;
            connection = null;
            projectPublication = closing ? projectConnection : null;
            if (closing) projectConnection = null;
            if (publication != null) publication.invalidate();
            publish();
        }
        // Never call another service while holding the authority monitor: Debug owns its own lock.
        CompletionStage<Void> publicationCleanup;
        try {
            if (publication != null) publication.close();
            if (projectPublication != null) projectPublication.close();
            publicationCleanup = CompletableFuture.completedFuture(null);
        } catch (Exception failure) {
            publicationCleanup =
                    CompletableFuture.failedFuture(
                            new IllegalStateException(
                                    "Connection cleanup failed; access is revoked"));
        }
        CompletionStage<Void> cleanup;
        try {
            for (var cancellation : cancellations) cancellation.run();
            if (operation != null) operation.cancel();
            CompletionStage<Void> stopped =
                    operation == null
                            ? CompletableFuture.completedFuture(null)
                            : operation.termination();
            CompletionStage<Void> shutdown = CompletableFuture.completedFuture(null);
            if (ownedRuntime != null) {
                ownedRuntime.cancel();
                shutdown = ownedRuntime.shutdown(discardUnsaved);
            }
            var shutdowns = new ArrayList<CompletableFuture<?>>();
            shutdowns.add(stopped.toCompletableFuture());
            shutdowns.add(shutdown.toCompletableFuture());
            shutdowns.add(idle);
            shutdowns.add(publisherIdle);
            shutdowns.add(saveIdle);
            shutdowns.add(publicationCleanup.toCompletableFuture());
            if (closing)
                for (var participant : projectShutdown) {
                    try {
                        shutdowns.add(participant.get().toCompletableFuture());
                    } catch (Exception failure) {
                        shutdowns.add(CompletableFuture.failedFuture(failure));
                    }
                }
            cleanup = CompletableFuture.allOf(shutdowns.toArray(CompletableFuture[]::new));
            cleanup = cleanup.whenComplete((v, failure) -> cleanups.forEach(Runnable::run));
            // Closing disposes documents; an explicit return must refresh them before unlocking.
            for (var p : participants)
                cleanup =
                        cleanup.thenCompose(v -> {
                            synchronized (this) {
                                if (closed) return CompletableFuture.completedFuture(null);
                            }
                            return p.refreshFromDisk();
                        });
        } catch (Exception failure) {
            cleanup = CompletableFuture.failedFuture(failure);
        }
        cleanup.whenComplete((v, failure) -> {
            final ControlResult outcome;
            synchronized (this) {
                if (failure == null) {
                    taskCleanup.removeAll(cleanups);
                    if (ownedRuntime != null) lastRuntimeObservation = ownedRuntime.observation();
                    runtime = null;
                    busy = false;
                    state = ControlState.MANUAL;
                    integratedActivity = false;
                    integratedFinishing = false;
                    integratedTask = null;
                    cleanupState = ControlObservation.Cleanup.COMPLETED;
                    diagnostics = List.of();
                    diagnosticResult = Map.of();
                    publish();
                    outcome =
                            ControlResult.of(ControlResult.Status.RETURNED, "")
                                    .withObservation(controlObservation());
                } else {
                    cleanupState = ControlObservation.Cleanup.FAILED;
                    var cause = failure;
                    while (cause instanceof CompletionException && cause.getCause() != null)
                        cause = cause.getCause();
                    cleanupFailure =
                            cause instanceof AutomationException domain
                                    ? domain.failure()
                                    : new AutomationFailure(
                                            AutomationFailure.Code.CLEANUP_FAILED,
                                            message(cause),
                                            Map.of(),
                                            Map.of("phase", "cleanup"));
                    diagnostics = List.of(message(failure));
                    publish();
                    outcome =
                            ControlResult.of(ControlResult.Status.CLEANUP_FAILED, message(failure))
                                    .withObservation(controlObservation());
                }
            }
            result.complete(outcome);
        });
        return result;
    }

    @Override
    public synchronized OperationHandle<AutomationOutcome> submit(
            TaskIdentity identity, String summary, Callable<AutomationOutcome> work) {
        requireTask(identity);
        if (integratedFinishing) throw new ControlDeniedException(ControlResult.Status.BUSY);
        if (busy) throw new ControlDeniedException(ControlResult.Status.BUSY);
        busy = true;
        record(summary);
        diagnosticResult = Map.of();
        var finalResult = new java.util.concurrent.atomic.AtomicReference<AutomationOutcome>();
        var failedObservation =
                new java.util.concurrent.atomic.AtomicReference<RuntimeObservation>();
        try {
            active =
                    executor.submit(
                            summary,
                            () -> {
                                final AutomationOutcome result;
                                try {
                                    result = work.call();
                                } catch (AutomationException failure) {
                                    failedObservation.set(failure.failure().observation());
                                    throw failure;
                                }
                                finalResult.set(result);
                                // Cancellation acknowledgement can precede a cooperative final
                                // result. Publish
                                // its known frame before worker termination, but never after task
                                // revocation.
                                synchronized (this) {
                                    if (valid(identity)) {
                                        diagnostics = result.diagnostics();
                                        if (result.capture() != null
                                                && runtime != null
                                                && runtime.sessionId()
                                                        .equals(result.capture().sessionId())) {
                                            capture = result.capture();
                                            stale =
                                                    result.observation() != null
                                                            && result.observation().captureStale();
                                        }
                                        publish();
                                    }
                                }
                                return result;
                            });
        } catch (RuntimeException failure) {
            busy = false;
            throw failure;
        }
        var operation = active;
        var subscription =
                operation.subscribe(s -> {
                    synchronized (this) {
                        if (active == operation) publish();
                    }
                });
        operation
                .completion()
                .whenComplete((outcome, failure) -> {
                    synchronized (this) {
                        if (!valid(identity) || active != operation) return;
                        diagnostics =
                                failure != null ? List.of(message(failure)) : outcome.diagnostics();
                        if (outcome != null
                                && outcome.capture() != null
                                && runtime != null
                                && runtime.sessionId().equals(outcome.capture().sessionId())) {
                            capture = outcome.capture();
                            stale =
                                    outcome.observation() != null
                                            && outcome.observation().captureStale();
                        }
                        publish();
                    }
                });
        var settled =
                operation
                        .termination()
                        .whenComplete((v, f) -> {
                            subscription.unsubscribe();
                            synchronized (this) {
                                if (active == operation) {
                                    busy = false;
                                    var result = finalResult.get();
                                    if (valid(identity)) {
                                        var observed =
                                                result != null && result.observation() != null
                                                        ? result.observation()
                                                        : failedObservation.get() != null
                                                                ? failedObservation.get()
                                                                : runtime == null
                                                                        ? lastRuntimeObservation
                                                                        : runtime.observation();
                                        if (runtime == null && failedObservation.get() != null)
                                            lastRuntimeObservation = observed;
                                        operationObservation =
                                                observed.withContext(
                                                        p.studio.api.values.ValueMaps.fields(
                                                                "projectRoot",
                                                                root.toString(),
                                                                "taskId",
                                                                identity.value(),
                                                                "operationId",
                                                                operation.id().value()));
                                    }
                                    if (valid(identity)
                                            && result != null
                                            && !result.diagnosticResult().isEmpty()) {
                                        var view = new LinkedHashMap<>(result.diagnosticResult());
                                        if (operation.snapshot().state()
                                                == OperationState.CANCELLED) {
                                            var resultSummary =
                                                    new LinkedHashMap<>(
                                                            (Map<String, Object>)
                                                                    view.getOrDefault(
                                                                            "summary", Map.of()));
                                            resultSummary.put("validationStatus", "cancelled");
                                            view.put("summary", resultSummary);
                                        }
                                        var context =
                                                new LinkedHashMap<>(
                                                        (Map<String, Object>)
                                                                view.getOrDefault(
                                                                        "context", Map.of()));
                                        context.put("operationId", operation.id().value());
                                        if (operation.snapshot().state() == OperationState.CANCELLED
                                                && context.containsKey("buildId"))
                                            context.put("buildId", null);
                                        view.put("context", context);
                                        diagnosticResult =
                                                p.studio.api.values.ValueMaps.object(view);
                                    }
                                    publish();
                                }
                            }
                        });
        // Waiting on the raw worker future does not wait for its dependent
        // callbacks. Expose the stage that also releases session admission.
        var handle =
                new OperationHandle<AutomationOutcome>() {
                    @Override
                    public OperationId id() {
                        return operation.id();
                    }

                    @Override
                    public OperationSnapshot snapshot() {
                        return operation.snapshot();
                    }

                    @Override
                    public CompletionStage<AutomationOutcome> completion() {
                        return operation.completion();
                    }

                    @Override
                    public CompletionStage<Void> termination() {
                        return settled;
                    }

                    @Override
                    public boolean cancel() {
                        return operation.cancel();
                    }

                    @Override
                    public OperationSubscription subscribe(Consumer<OperationSnapshot> observer) {
                        return operation.subscribe(observer);
                    }
                };
        publish();
        return handle;
    }

    @Override
    public synchronized void attachRuntime(TaskIdentity identity, ManagedHeadlessSession next) {
        requireRuntimeAuthority(identity);
        if (runtime != null) throw new ControlDeniedException(ControlResult.Status.BUSY);
        runtime = Objects.requireNonNull(next);
        stale = capture != null;
        record("runtime " + next.sessionId());
        publish();
    }

    @Override
    public synchronized void markCaptureStale() {
        stale = capture != null;
        publish();
    }

    @Override
    public synchronized void runtimeObserved(TaskIdentity identity) {
        if (valid(identity)) publish();
    }

    @Override
    public synchronized void detachRuntime(TaskIdentity identity, ManagedHeadlessSession previous) {
        requireRuntimeAuthority(identity);
        if (runtime != previous) throw new IllegalStateException("Runtime ownership changed");
        lastRuntimeObservation = previous.observation();
        runtime = null;
        stale = capture != null;
        publish();
    }

    private void requireRuntimeAuthority(TaskIdentity identity) {
        if (identity != null) requireTask(identity);
        else if (closed || state != ControlState.MANUAL || manualOperations == 0)
            throw new ControlDeniedException(ControlResult.Status.BUSY);
    }

    private boolean valid(TaskIdentity identity) {
        return !closed
                && state == ControlState.AGENT_WORKING
                && task != null
                && task.equals(identity);
    }

    private void requireTask(TaskIdentity identity) {
        if (!valid(identity)) throw new ControlDeniedException(ControlResult.Status.INVALID_TASK);
    }

    private void record(String call) {
        calls.addLast(Objects.requireNonNullElse(call, ""));
        while (calls.size() > 50) calls.removeFirst();
    }

    private void publish() {
        var value = snapshot();
        listeners.forEach(l -> notifyListener(l, value));
    }

    private static void notifyListener(
            Consumer<AutomationSnapshot> listener, AutomationSnapshot value) {
        try {
            listener.accept(value);
        } catch (RuntimeException ignored) {
            /* Observation cannot change authority. */
        }
    }

    private synchronized CompletionStage<ControlResult> result(
            ControlResult.Status status, String text) {
        return CompletableFuture.completedFuture(
                ControlResult.of(status, text).withObservation(controlObservation()));
    }

    private static String message(Throwable failure) {
        while (failure instanceof CompletionException && failure.getCause() != null)
            failure = failure.getCause();
        if (failure instanceof AutomationException nativeFailure
                && nativeFailure.failure().code() == AutomationFailure.Code.MEMCARD_ERROR)
            return nativeFailure.getMessage() + "\n" + nativeFailure.failure().runtimeError();
        return Objects.requireNonNullElse(failure.getMessage(), failure.getClass().getSimpleName());
    }
}
