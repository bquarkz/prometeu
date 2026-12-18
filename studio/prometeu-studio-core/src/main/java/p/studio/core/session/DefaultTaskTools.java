package p.studio.core.session;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import p.studio.api.automation.*;
import p.studio.api.operation.*;
import p.studio.api.project.ProjectCatalog;
import p.studio.api.shipper.ShipperPrepareResult;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.runtime.HeadlessGateway;
import p.studio.core.shipper.SavedProjectPreparation;

/** Task-local correlation over the existing project authority and operation executor. */
public final class DefaultTaskTools implements TaskTools {
    private final ProjectAccessRegistry projects;
    private final ProjectCatalog catalog;
    private final SavedProjectPreparation shipper;
    private final Optional<HeadlessGateway> gateway;
    private final Map<TaskIdentity, TaskData> tasks = new ConcurrentHashMap<>();

    public DefaultTaskTools(
            ProjectAccessRegistry projects,
            ProjectCatalog catalog,
            SavedProjectPreparation shipper,
            Optional<HeadlessGateway> gateway) {
        this.projects = projects;
        this.catalog = catalog;
        this.shipper = shipper;
        this.gateway = gateway;
    }

    @Override
    public ControlResult acquire(Path root) {
        return projects.requireAutomation(root).acquire();
    }

    @Override
    public CompletionStage<ControlResult> release(Path root, String id) {
        var session = projects.requireAutomation(root);
        return session.release(requireTask(session, id));
    }

    @Override
    public TrackedOperation build(Path root, String id, String request) {
        return build(root, id, request, GuestTests.PRODUCTION);
    }

    @Override
    public TrackedOperation build(Path root, String id, String request, String targetId) {
        String selected = new GuestTests.Selection(targetId).targetId();
        return start(
                root,
                id,
                request,
                new Parameters("build", null, selected),
                (data, record) -> {
                    stopRuntime(data);
                    data.session.markCaptureStale();
                    // Artifacts are mutable in place. Old IDs must never boot newly overwritten
                    // files.
                    if (GuestTests.PRODUCTION.equals(selected))
                        data.builds
                                .entrySet()
                                .removeIf(entry ->
                                        GuestTests.PRODUCTION.equals(
                                                entry.getValue()
                                                        .context()
                                                        .getOrDefault(
                                                                "targetId",
                                                                GuestTests.PRODUCTION)));
                    String candidateId = UUID.randomUUID().toString();
                    var result =
                            shipper.prepareNow(
                                            catalog.openProject(data.task.projectRoot()),
                                            new BuildSelection(selected, candidateId),
                                            ignored -> {})
                                    .withExecutionSources(
                                            p.studio.api.execution.ExecutionSources.EMPTY)
                                    .withContext(Map.of("targetId", selected));
                    if (Thread.currentThread().isInterrupted()
                            || record.handle != null
                                    && record.handle.snapshot().state() == OperationState.CANCELLED)
                        result = result.asCancelled();
                    if (result.success() && !Thread.currentThread().isInterrupted()) {
                        record.buildId = candidateId;
                        data.builds.put(record.buildId, result);
                    }
                    record.build =
                            result.withContext(
                                    p.studio.api.values.ValueMaps.fields(
                                            "projectRoot",
                                            data.task.projectRoot().toString(),
                                            "taskId",
                                            data.task.value(),
                                            "clientRequestId",
                                            record.request,
                                            "buildId",
                                            record.buildId));
                    if (record.buildId != null) data.builds.put(record.buildId, record.build);
                    return new AutomationOutcome(
                            result.status()
                                            == p.studio.api.shipper.ShipperPreparationStatus
                                                    .CANCELLED
                                    ? AutomationOutcome.Kind.CANCELLED
                                    : AutomationOutcome.Kind.SUCCEEDED,
                            0,
                            0,
                            result.diagnostics(),
                            null,
                            record.build.diagnosticView());
                });
    }

    @Override
    public TrackedOperation advance(Path root, String id, String request, long frames) {
        if (frames < 0) throw new IllegalArgumentException("frames must be nonnegative");
        return start(
                root,
                id,
                request,
                new Parameters("advance", frames),
                (data, record) -> {
                    var runtime = requireRuntime(data);
                    data.session.markCaptureStale();
                    var result =
                            runtime.advance(
                                    frames,
                                    progress -> {
                                        if (!Objects.equals(progress.requestedFrames(), frames))
                                            throw new IllegalArgumentException(
                                                    "Invalid runtime progress");
                                        record.progress = progress;
                                        data.session.runtimeObserved(data.task);
                                    });
                    var observed = result.observation();
                    if (observed == null) {
                        // Embedded gateways may not expose passive native state. Their explicit
                        // outcome still confirms progress/capture without proving a boot phase.
                        observed = runtime.observation();
                        if (observed.buildId() == null && result.capture() != null)
                            observed =
                                    RuntimeObservation.unknown(
                                            runtime.sessionId(), result.capture().buildId());
                        observed =
                                observed.withProgress(
                                        new TrackedOperation.Progress(
                                                result.requestedFrames(),
                                                result.completedFrames()));
                        if (result.capture() != null)
                            observed = observed.withCapture(result.capture());
                    }
                    record.observation =
                            observed.withContext(
                                    Map.of(
                                            "projectRoot",
                                            data.task.projectRoot().toString(),
                                            "taskId",
                                            data.task.value(),
                                            "clientRequestId",
                                            record.request));
                    record.runtime =
                            new AutomationOutcome(
                                    result.kind(),
                                    result.requestedFrames(),
                                    result.completedFrames(),
                                    result.diagnostics(),
                                    result.capture(),
                                    result.diagnosticResult(),
                                    record.observation);
                    record.progress =
                            new TrackedOperation.Progress(
                                    result.requestedFrames(), result.completedFrames());
                    return record.runtime;
                });
    }

    private TrackedOperation start(
            Path root, String id, String request, Parameters parameters, Work work) {
        if (request == null || request.isBlank())
            throw new IllegalArgumentException("clientRequestId required");
        var session = projects.requireAutomation(root);
        synchronized (session) {
            var data =
                    data(
                            session,
                            id); // Authority always precedes cache access, even for a duplicate.
            var existing = data.requests.get(request);
            if (existing != null) {
                if (!existing.parameters.equals(parameters))
                    throw failure(
                            AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                            "clientRequestId has different parameters");
                return tracked(data, existing);
            }
            if (parameters.frames != null
                    && parameters.frames > requireRuntime(data).maxFramesPerAdvance())
                throw failure(
                        AutomationFailure.Code.LIMIT_EXCEEDED,
                        "Advance exceeds the runtime's effective frame limit");
            var record = new Record(request, parameters);
            record.handle =
                    session.submit(
                            data.task,
                            parameters.kind,
                            () -> {
                                try {
                                    return work.run(data, record);
                                } catch (Exception error) {
                                    if (error instanceof AutomationException domain)
                                        record.failure = domain.failure();
                                    else if (!(error instanceof InterruptedException)
                                            && !(error instanceof CancellationException))
                                        record.failure =
                                                new AutomationFailure(
                                                        AutomationFailure.Code
                                                                .INFRASTRUCTURE_FAILURE,
                                                        "Managed operation failed");
                                    throw error;
                                } finally {
                                    if (record.observation == null && data.runtime != null)
                                        record.observation = data.runtime.observation();
                                }
                            });
            // Rejected work never reserves a request ID. The authority monitor makes start/dedup
            // atomic.
            data.requests.put(request, record);
            data.operations.put(record.handle.id().value(), record);
            record.handle
                    .completion()
                    .whenComplete((result, error) -> {
                        if (error != null
                                && !(error instanceof CancellationException)
                                && record.failure == null)
                            record.failure =
                                    new AutomationFailure(
                                            AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                                            "Managed worker failed");
                    });
            return tracked(data, record);
        }
    }

    @Override
    public TrackedOperation operation(Path root, String id, OperationLookup lookup) {
        var session = projects.requireAutomation(root);
        synchronized (session) {
            var data = data(session, id);
            return tracked(data, find(data, lookup));
        }
    }

    @Override
    public boolean cancel(Path root, String id, String operationId) {
        var session = projects.requireAutomation(root);
        synchronized (session) {
            var data = data(session, id);
            var record = find(data, new OperationLookup(operationId, null));
            var runtime = record.parameters.frames == null ? null : data.runtime;
            if (record.handle.termination().toCompletableFuture().isDone()) return false;
            // Keep admission closed until cancellation targets this operation, not its successor.
            if (runtime != null) runtime.cancel();
            return record.handle.cancel();
        }
    }

    @Override
    public HeadlessReply headless(
            Path root,
            String id,
            HeadlessAction action,
            String buildId,
            Map<String, Object> input) {
        var session = projects.requireAutomation(root);
        final OperationHandle<AutomationOutcome> handle;
        var reply = new AtomicReference<HeadlessReply>();
        synchronized (session) {
            var data = data(session, id);
            handle =
                    session.submit(
                            data.task,
                            "headless " + action,
                            () -> {
                                HeadlessReply result;
                                if (action == HeadlessAction.BOOT) {
                                    if (data.runtime != null && !data.reset)
                                        throw failure(
                                                AutomationFailure.Code.BUSY,
                                                "A headless session is already active");
                                    var build = buildId == null ? null : data.builds.get(buildId);
                                    if (build == null)
                                        throw failure(
                                                AutomationFailure.Code.BUILD_NOT_FOUND,
                                                "No successful current task build with this ID");
                                    if (data.runtime != null) {
                                        if (!buildId.equals(data.runtimeBuildId))
                                            throw failure(
                                                    AutomationFailure.Code.BUILD_NOT_FOUND,
                                                    "Reset session belongs to another build");
                                        result = data.runtime.call(HeadlessAction.BOOT, input);
                                    } else {
                                        var port =
                                                gateway.orElseThrow(() ->
                                                        failure(
                                                                AutomationFailure.Code
                                                                        .RUNTIME_UNAVAILABLE,
                                                                "Headless process adapter is not composed"));
                                        var runtime =
                                                port.boot(
                                                        catalog.openProject(
                                                                data.task.projectRoot()),
                                                        buildId,
                                                        build,
                                                        input);
                                        try {
                                            session.attachRuntime(data.task, runtime);
                                        } catch (RuntimeException denied) {
                                            runtime.cancel();
                                            runtime.shutdown().toCompletableFuture().join();
                                            throw denied;
                                        }
                                        data.runtime = runtime;
                                        data.runtimeBuildId = buildId;
                                        result = runtime.bootReply();
                                    }
                                    data.reset = false;
                                } else if (action == HeadlessAction.SHUTDOWN) {
                                    try {
                                        result =
                                                requireRuntime(data)
                                                        .stop(input)
                                                        .toCompletableFuture()
                                                        .join();
                                    } catch (CompletionException failure) {
                                        if (failure.getCause() instanceof RuntimeException cause)
                                            throw cause;
                                        throw failure;
                                    }
                                    data.session.detachRuntime(data.task, data.runtime);
                                    data.runtime = null;
                                    data.runtimeBuildId = null;
                                    data.reset = false;
                                } else {
                                    result = requireRuntime(data).call(action, input);
                                    if (action == HeadlessAction.RESET) {
                                        data.reset = true;
                                        session.markCaptureStale();
                                    }
                                }
                                reply.set(result);
                                var observed = result.values().get("observation");
                                return new AutomationOutcome(
                                        AutomationOutcome.Kind.SUCCEEDED,
                                        0,
                                        0,
                                        List.of(),
                                        result.capture(),
                                        Map.of(),
                                        observed instanceof RuntimeObservation observation
                                                ? observation
                                                : null);
                            });
        }
        try {
            handle.completion().toCompletableFuture().get();
            handle.termination().toCompletableFuture().get();
            synchronized (session) {
                var identity = requireTask(session, id);
                var result = reply.get();
                var values = new LinkedHashMap<>(result.values());
                if (values.get("observation") instanceof RuntimeObservation observed)
                    values.put(
                            "observation",
                            observed.withContext(
                                    Map.of(
                                            "projectRoot",
                                            identity.projectRoot().toString(),
                                            "taskId",
                                            id,
                                            "operationId",
                                            handle.id().value())));
                return new HeadlessReply(values, result.capture());
            }
        } catch (InterruptedException error) {
            handle.cancel();
            Thread.currentThread().interrupt();
            throw failure(
                    AutomationFailure.Code.INFRASTRUCTURE_FAILURE, "Headless call interrupted");
        } catch (ExecutionException error) {
            handle.termination().toCompletableFuture().join();
            synchronized (session) {
                requireTask(session, id);
            }
            if (error.getCause() instanceof AutomationException domain) {
                var original = domain.failure();
                var context =
                        Map.<String, Object>of(
                                "projectRoot",
                                session.snapshot().projectRoot().toString(),
                                "taskId",
                                id,
                                "operationId",
                                handle.id().value());
                var details = new LinkedHashMap<>(original.details());
                details.put("context", context);
                throw new AutomationException(
                        new AutomationFailure(
                                original.code(),
                                original.message(),
                                original.runtimeError(),
                                details,
                                original.observation() == null
                                        ? null
                                        : original.observation().withContext(context)));
            }
            if (error.getCause() instanceof RuntimeException cause) throw cause;
            throw failure(AutomationFailure.Code.INFRASTRUCTURE_FAILURE, "Headless call failed");
        } catch (CancellationException error) {
            throw failure(AutomationFailure.Code.INFRASTRUCTURE_FAILURE, "Headless call cancelled");
        }
    }

    private void stopRuntime(TaskData data) {
        var runtime = data.runtime;
        if (runtime == null) return;
        runtime.cancel();
        try {
            runtime.shutdown().toCompletableFuture().join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw failure;
        }
        data.session.detachRuntime(data.task, runtime);
        data.runtime = null;
        data.runtimeBuildId = null;
        data.reset = false;
    }

    private TaskData data(AutomationSession session, String id) {
        var task = requireTask(session, id);
        var data = tasks.get(task);
        if (data == null) {
            data = new TaskData(session, task);
            tasks.put(task, data);
            session.onTaskEnd(task, () -> tasks.remove(task));
        }
        return data;
    }

    private static TaskIdentity requireTask(AutomationSession session, String id) {
        var state = session.snapshot();
        if (state.closed()
                || state.state() != ControlState.AGENT_WORKING
                || state.task() == null
                || !state.task().value().equals(id))
            throw new ControlDeniedException(ControlResult.Status.INVALID_TASK);
        return state.task();
    }

    private static HeadlessGateway.Session requireRuntime(TaskData data) {
        if (data.runtime == null)
            throw failure(
                    AutomationFailure.Code.SESSION_NOT_FOUND, "No active task headless session");
        return data.runtime;
    }

    private static Record find(TaskData data, OperationLookup key) {
        var record =
                key.operationId() == null
                        ? data.requests.get(key.clientRequestId())
                        : data.operations.get(key.operationId());
        if (record == null)
            throw failure(
                    AutomationFailure.Code.OPERATION_NOT_FOUND, "No such operation in this task");
        return record;
    }

    private static TrackedOperation tracked(TaskData data, Record record) {
        // Results become final only when the worker has stopped, including acknowledged
        // cancellation.
        boolean done = record.handle.termination().toCompletableFuture().isDone();
        var snapshot = record.handle.snapshot();
        if (!done
                && (snapshot.state() == OperationState.SUCCEEDED
                        || snapshot.state() == OperationState.FAILED))
            snapshot =
                    new OperationSnapshot(
                            snapshot.id(),
                            OperationState.RUNNING,
                            snapshot.updatedAt(),
                            snapshot.summary());
        if (done && snapshot.state() == OperationState.CANCELLED && record.build != null) {
            if (record.buildId != null) data.builds.remove(record.buildId);
            record.buildId = null;
            record.build =
                    record.build
                            .asCancelled()
                            .withContext(p.studio.api.values.ValueMaps.fields("buildId", null));
        }
        var current = data.session.snapshot();
        var captured = record.runtime == null ? null : record.runtime.capture();
        boolean stale =
                captured != null
                        && (current.stale()
                                || current.capture() == null
                                || !captured.sessionId().equals(current.capture().sessionId())
                                || !captured.buildId().equals(current.capture().buildId())
                                || !captured.logicalFrameIndex()
                                        .equals(current.capture().logicalFrameIndex())
                                || !captured.frameId().equals(current.capture().frameId()));
        var identity =
                p.studio.api.values.ValueMaps.fields(
                        "projectRoot",
                        data.task.projectRoot().toString(),
                        "taskId",
                        data.task.value(),
                        "operationId",
                        record.handle.id().value(),
                        "clientRequestId",
                        record.request);
        return new TrackedOperation(
                snapshot,
                record.request,
                record.progress,
                done ? record.buildId : null,
                done && record.build != null
                        ? record.build.withContext(
                                Map.of("operationId", record.handle.id().value()))
                        : null,
                done ? record.runtime : null,
                done ? record.failure : null,
                done,
                stale,
                done && record.observation != null
                        ? record.observation.withContext(identity)
                        : null,
                current.runtimeObservation());
    }

    private static AutomationException failure(AutomationFailure.Code code, String message) {
        return new AutomationException(code, message);
    }

    private record Parameters(String kind, Long frames, String targetId) {
        Parameters(String kind, Long frames) {
            this(kind, frames, GuestTests.PRODUCTION);
        }
    }

    @FunctionalInterface
    private interface Work {
        AutomationOutcome run(TaskData data, Record record) throws Exception;
    }

    private static final class Record {
        final String request;
        final Parameters parameters;
        OperationHandle<AutomationOutcome> handle;
        volatile TrackedOperation.Progress progress;
        volatile String buildId;
        volatile ShipperPrepareResult build;
        volatile AutomationOutcome runtime;
        volatile AutomationFailure failure;
        volatile RuntimeObservation observation;

        Record(String request, Parameters parameters) {
            this.request = request;
            this.parameters = parameters;
            progress = new TrackedOperation.Progress(parameters.frames, null);
        }
    }

    private static final class TaskData {
        final AutomationSession session;
        final TaskIdentity task;
        final Map<String, Record> requests = new HashMap<>(), operations = new HashMap<>();
        final Map<String, ShipperPrepareResult> builds = new ConcurrentHashMap<>();
        volatile HeadlessGateway.Session runtime;
        String runtimeBuildId;
        boolean reset;

        TaskData(AutomationSession session, TaskIdentity task) {
            this.session = session;
            this.task = task;
        }
    }
}
