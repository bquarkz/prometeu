package p.studio.core.session;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import p.studio.api.automation.*;
import p.studio.api.operation.*;
import p.studio.api.project.*;
import p.studio.api.values.ValueMaps;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.runtime.*;
import p.studio.core.shipper.SavedProjectPreparation;

/** One bounded test runner, admitted by the existing manual lease or current-task worker. */
public final class DefaultGuestTestTools implements GuestTestTools, AutoCloseable {
    private final ProjectAccessRegistry projects;
    private final ProjectCatalog catalog;
    private final SavedProjectPreparation shipper;
    private final HeadlessGateway gateway;
    private final GuestTestSupport support;
    private final GuestTests.Decoder decoder;
    private final OperationExecutor executor;
    private final Map<Path, List<Run>> runs = new ConcurrentHashMap<>();
    private final ScheduledExecutorService deadlines =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("guest-test-deadlines").factory());

    public DefaultGuestTestTools(
            ProjectAccessRegistry projects,
            ProjectCatalog catalog,
            SavedProjectPreparation shipper,
            HeadlessGateway gateway,
            GuestTestSupport support,
            GuestTests.Decoder decoder,
            OperationExecutor executor) {
        this.projects = projects;
        this.catalog = catalog;
        this.shipper = shipper;
        this.gateway = gateway;
        this.support = support;
        this.decoder = decoder;
        this.executor = executor;
    }

    private AutomationSession authorize(Path root, String task) {
        Path project = projects.requireOpenRoot(root);
        var session = projects.requireAutomation(project);
        var snapshot = session.snapshot();
        if (snapshot.closed()) throw new ControlDeniedException(ControlResult.Status.CLOSED);
        if (task != null
                && (snapshot.state() != ControlState.AGENT_WORKING
                        || snapshot.task() == null
                        || !task.equals(snapshot.task().value())))
            throw new ControlDeniedException(ControlResult.Status.INVALID_TASK);
        return session;
    }

    @Override
    public GuestTests.Catalog targets(Path root, String task) {
        authorize(root, task);
        return support.targets(catalog.openProject(root));
    }

    @Override
    public View start(Path root, String task, String requestId, Request request) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 256)
            throw new IllegalArgumentException("Bounded clientRequestId required");
        var session = authorize(root, task);
        Path project = projects.requireOpenRoot(root);
        synchronized (session) {
            authorize(project, task);
            var records = runs.computeIfAbsent(project, ignored -> new CopyOnWriteArrayList<>());
            var prior =
                    records.stream()
                            .filter(r ->
                                    Objects.equals(r.task, task) && r.requestId.equals(requestId))
                            .findFirst()
                            .orElse(null);
            if (prior != null) {
                if (!prior.request.equals(request))
                    throw new AutomationException(
                            AutomationFailure.Code.CLIENT_REQUEST_CONFLICT,
                            "Test request parameters changed");
                return view(prior, session);
            }
            var target =
                    targets(project, task).targets().stream()
                            .filter(t -> t.id().equals(request.targetId()))
                            .findFirst()
                            .orElseThrow(
                                    () -> new IllegalArgumentException("Undeclared test target"));
            if (session.runtimeAttached())
                throw new AutomationException(
                        AutomationFailure.Code.BUSY,
                        "Stop the current managed runtime before testing");
            if (records.stream().anyMatch(r -> !r.settled.isDone()))
                throw new AutomationException(
                        AutomationFailure.Code.BUSY, "Another project test worker is active");
            var appId =
                    Objects.requireNonNull(
                            catalog.openProject(project).appId(), "Project identity required");
            var run =
                    new Run(
                            project,
                            task,
                            requestId,
                            request,
                            target,
                            session,
                            session.snapshot().task());
            if (task == null) run.lease = projects.enterExecution(project);
            try {
                var ready = new CountDownLatch(1);
                java.util.concurrent.Callable<AutomationOutcome> work =
                        () -> {
                            ready.await();
                            return execute(run);
                        };
                run.handle =
                        task == null
                                ? executor.submit("Guest tests: " + target.id(), work)
                                : session.submit(run.identity, "Guest tests: " + target.id(), work);
                records.add(run);
                if (run.lease != null) run.lease.onProjectClose(run.handle::cancel);
                run.handle
                        .termination()
                        .whenComplete((value, error) -> {
                            try {
                                if (run.result == null) {
                                    run.result =
                                            new GuestTranscript(run.target, appId, decoder)
                                                    .result(
                                                            run.runId,
                                                            run.buildId,
                                                            run.handle.id().value(),
                                                            run.requestId,
                                                            GuestTests.Completion.cancelled,
                                                            null);
                                    try {
                                        support.completed(
                                                catalog.openProject(run.root),
                                                run.runId,
                                                run.result);
                                    } catch (Exception retained) {
                                        run.result =
                                                run.result.withContext(
                                                        Map.of(
                                                                "resultStorageFailure",
                                                                Objects.requireNonNullElse(
                                                                        retained.getMessage(),
                                                                        "Result storage unavailable")));
                                    }
                                }
                            } finally {
                                if (run.lease != null) run.lease.close();
                                run.settled.complete(null);
                            }
                        });
                ready.countDown();
                return view(run, session);
            } catch (RuntimeException error) {
                if (run.lease != null) run.lease.close();
                throw error;
            }
        }
    }

    private AutomationOutcome execute(Run run) throws Exception {
        var project = catalog.openProject(run.root);
        String buildId = UUID.randomUUID().toString();
        var transcript =
                new GuestTranscript(
                        run.target,
                        Objects.requireNonNull(project.appId(), "Project identity required"),
                        decoder,
                        16 * 1024 * 1024,
                        id -> support.admitsCheckpoint(run.root, id));
        run.transcript = transcript;
        GuestTests.Completion completion = GuestTests.Completion.running;
        AutomationFailure failure = null;
        CanonicalCapture capture = null;
        var context = new LinkedHashMap<String, Object>();
        context.put("projectRoot", run.root.toString());
        context.put("taskId", run.task);
        context.put("media", run.request.media().name());
        context.put("reopenRunId", run.request.reopenRunId());
        context.put("discardUnsaved", run.request.discardUnsaved());
        context.put(
                "runnerLimits",
                Map.of(
                        "maxFrames",
                        run.request.maxFrames(),
                        "blockFrames",
                        run.request.blockFrames(),
                        "timeoutMs",
                        run.request.timeoutMs()));
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(run.request.timeoutMs());
        var worker = Thread.currentThread();
        var alarm =
                deadlines.schedule(
                        () -> {
                            run.timedOut = true;
                            var runtime = run.runtime;
                            if (runtime != null) runtime.cancel();
                            worker.interrupt();
                        },
                        run.request.timeoutMs(),
                        TimeUnit.MILLISECONDS);
        try {
            checkInterrupted();
            var build =
                    shipper.prepareNow(
                            project, new BuildSelection(run.target.id(), buildId), ignored -> {});
            context.put("buildProvenance", build.context());
            context.put("buildDiagnostics", build.diagnosticView());
            if (!build.success())
                throw new AutomationException(
                        new AutomationFailure(
                                AutomationFailure.Code.BUILD_NOT_FOUND,
                                "Test build did not complete",
                                Map.of(),
                                build.diagnosticView()));
            run.buildId = buildId;
            if (!run.target.equals(support.targetAtBuild(project, build, run.target.id())))
                throw new IllegalArgumentException(
                        "Test target definition changed after request admission");
            transcript =
                    new GuestTranscript(
                            run.target,
                            support.applicationId(build),
                            decoder,
                            16 * 1024 * 1024,
                            id -> support.admitsCheckpoint(run.root, id));
            run.transcript = transcript;
            checkInterrupted();
            var media = support.media(project, run.runId, run.request);
            context.put("bootOptions", media);
            run.runtime = gateway.bootTest(project, buildId, build, media);
            try {
                run.session.attachRuntime(run.task == null ? null : run.identity, run.runtime);
                run.attached = true;
            } catch (RuntimeException denied) {
                run.runtime.shutdown(run.request.discardUnsaved()).toCompletableFuture().join();
                throw denied;
            }
            drain(run, transcript);
            while (!transcript.finished()) {
                checkInterrupted();
                if (System.nanoTime() >= deadline
                        || run.completedFrames >= run.request.maxFrames()) {
                    completion = GuestTests.Completion.timed_out;
                    context.put(
                            "completionReason",
                            run.completedFrames >= run.request.maxFrames()
                                    ? "frame_limit"
                                    : "wall_timeout");
                    break;
                }
                long block =
                        Math.min(
                                Math.min(
                                        run.request.blockFrames(),
                                        run.runtime.maxFramesPerAdvance()),
                                run.request.maxFrames() - run.completedFrames);
                if (block < 1)
                    throw new AutomationException(
                            AutomationFailure.Code.LIMIT_EXCEEDED,
                            "Runtime cannot advance a test block");
                final long before = run.completedFrames;
                var advanced =
                        run.runtime.advance(
                                block,
                                p -> {
                                    run.progress =
                                            new TrackedOperation.Progress(
                                                    run.request.maxFrames(),
                                                    before
                                                            + Objects.requireNonNullElse(
                                                                    p.completedFrames(), 0L));
                                    if (run.task != null) run.session.runtimeObserved(run.identity);
                                });
                run.completedFrames += advanced.completedFrames();
                capture = advanced.capture();
                drain(run, transcript);
                if (advanced.kind() == AutomationOutcome.Kind.CANCELLED) {
                    completion =
                            run.timedOut
                                    ? GuestTests.Completion.timed_out
                                    : GuestTests.Completion.cancelled;
                    break;
                }
                if (advanced.kind() != AutomationOutcome.Kind.SUCCEEDED) {
                    failure = nativeFailure(advanced);
                    completion = GuestTests.Completion.infrastructure_failure;
                    break;
                }
            }
            if (completion == GuestTests.Completion.running)
                completion =
                        transcript.failedInfrastructure()
                                ? GuestTests.Completion.infrastructure_failure
                                : GuestTests.Completion.completed;
            if (capture != null)
                context.put(
                        "captureArtifactId",
                        support.retainCapture(
                                run.root,
                                run.runId,
                                run.handle.id().value(),
                                run.requestId,
                                capture));
        } catch (InterruptedException | CancellationException cancelled) {
            completion =
                    run.timedOut
                            ? GuestTests.Completion.timed_out
                            : GuestTests.Completion.cancelled;
            Thread.interrupted();
            if (run.runtime != null) run.runtime.cancel();
        } catch (Exception problem) {
            completion =
                    run.timedOut
                            ? GuestTests.Completion.timed_out
                            : Thread.currentThread().isInterrupted()
                                            || run.handle.snapshot().state()
                                                    == OperationState.CANCELLED
                                    ? GuestTests.Completion.cancelled
                                    : GuestTests.Completion.infrastructure_failure;
            Throwable cause = problem;
            while (cause instanceof CompletionException && cause.getCause() != null)
                cause = cause.getCause();
            failure =
                    cause instanceof AutomationException domain
                            ? domain.failure()
                            : new AutomationFailure(
                                    AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                                    Objects.requireNonNullElse(
                                            cause.getMessage(), cause.getClass().getSimpleName()));
        } finally {
            alarm.cancel(false);
            boolean interrupted = Thread.interrupted();
            if (run.runtime != null) {
                try {
                    drain(run, transcript);
                } catch (Exception unread) {
                    context.put(
                            "finalLogReadFailure",
                            Objects.requireNonNullElse(
                                    unread.getMessage(), "Native logs unavailable"));
                    if (failure == null && completion == GuestTests.Completion.completed) {
                        failure =
                                new AutomationFailure(
                                        AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                                        "Final native logs unavailable");
                        completion = GuestTests.Completion.infrastructure_failure;
                    }
                }
                context.put("runtimeObservation", observationValues(run.runtime.observation()));
                try {
                    closeRuntime(run, run.request.discardUnsaved());
                    context.put("runtimeClosed", true);
                } catch (RuntimeException refused) {
                    context.put("runtimeClosed", false);
                    var cause = refused;
                    while (cause instanceof CompletionException
                            && cause.getCause() instanceof RuntimeException nested) cause = nested;
                    context.put(
                            "cleanupFailure",
                            cause instanceof AutomationException domain
                                    ? ValueMaps.fields(
                                            "code",
                                            domain.failure().code().name(),
                                            "message",
                                            domain.failure().message(),
                                            "runtimeError",
                                            domain.failure().runtimeError())
                                    : Map.of(
                                            "message",
                                            Objects.requireNonNullElse(
                                                    cause.getMessage(), "Cleanup refused")));
                    if (failure == null)
                        failure =
                                cause instanceof AutomationException domain
                                        ? domain.failure()
                                        : new AutomationFailure(
                                                AutomationFailure.Code.CLEANUP_FAILED,
                                                "Test runtime cleanup refused");
                    if (completion == GuestTests.Completion.completed)
                        completion = GuestTests.Completion.infrastructure_failure;
                }
            }
            run.completedFrames =
                    Math.max(
                            run.completedFrames,
                            Objects.requireNonNullElse(run.progress.completedFrames(), 0L));
            context.put("completedFrames", run.completedFrames);
            run.result =
                    transcript
                            .result(
                                    run.runId,
                                    run.buildId,
                                    run.handle.id().value(),
                                    run.requestId,
                                    completion,
                                    failure)
                            .withContext(context);
            try {
                support.completed(project, run.runId, run.result);
            } catch (Exception storage) {
                run.result =
                        transcript
                                .result(
                                        run.runId,
                                        run.buildId,
                                        run.handle.id().value(),
                                        run.requestId,
                                        GuestTests.Completion.infrastructure_failure,
                                        new AutomationFailure(
                                                AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                                                "Cannot retain test result: "
                                                        + storage.getMessage()))
                                .withContext(context);
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
        return new AutomationOutcome(
                completion == GuestTests.Completion.cancelled
                        ? AutomationOutcome.Kind.CANCELLED
                        : run.result.verdict() == GuestTests.CaseState.infrastructure_failure
                                ? AutomationOutcome.Kind.INFRASTRUCTURE_FAILURE
                                : AutomationOutcome.Kind.SUCCEEDED,
                run.request.maxFrames(),
                run.completedFrames,
                List.of("Guest test verdict: " + run.result.verdict()),
                capture,
                Map.of());
    }

    static AutomationFailure nativeFailure(AutomationOutcome outcome) {
        Object original =
                outcome.observation() == null
                        ? null
                        : outcome.observation()
                                .nativeDetails()
                                .get(
                                        outcome.kind() == AutomationOutcome.Kind.GUEST_FAULT
                                                ? "fault"
                                                : "error");
        @SuppressWarnings("unchecked")
        var nativeCause =
                original instanceof Map<?, ?> value
                        ? ValueMaps.object((Map<String, Object>) value)
                        : Map.<String, Object>of();
        String message =
                String.valueOf(
                        nativeCause.getOrDefault(
                                "message",
                                nativeCause.getOrDefault(
                                        "summary", "Guest execution stopped: " + outcome.kind())));
        return new AutomationFailure(
                AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                message,
                nativeCause,
                Map.of("stop", outcome.kind().name()),
                outcome.observation());
    }

    private static Map<String, Object> observationValues(RuntimeObservation value) {
        return ValueMaps.fields(
                "sessionId",
                value.sessionId(),
                "buildId",
                value.buildId(),
                "lifecycle",
                value.lifecycle().name(),
                "nativeDetails",
                value.nativeDetails());
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted())
            throw new InterruptedException("Guest test cancelled");
    }

    private static void drain(Run run, GuestTranscript transcript) throws Exception {
        while (true) {
            var page = run.runtime.logs(transcript.cursor(), 128);
            transcript.accept(page);
            if (transcript.failedInfrastructure()
                    || Objects.equals(transcript.cursor(), page.newestSequence())) return;
        }
    }

    private static void closeRuntime(Run run, boolean discard) {
        var runtime = run.runtime;
        if (runtime == null) return;
        try {
            runtime.shutdown(discard).toCompletableFuture().join();
        } catch (CompletionException error) {
            if (error.getCause() instanceof RuntimeException domain) throw domain;
            throw error;
        }
        var snapshot = run.session.snapshot();
        if (run.attached
                && run.session.runtimeAttached()
                && Objects.equals(snapshot.runtimeObservation().sessionId(), runtime.sessionId())
                && !snapshot.closed()
                && (run.task == null
                        ? snapshot.state() == ControlState.MANUAL
                        : snapshot.task() != null && snapshot.task().equals(run.identity)))
            run.session.detachRuntime(run.task == null ? null : run.identity, runtime);
        run.runtime = null;
        run.attached = false;
    }

    @Override
    public View get(Path root, String task, OperationLookup lookup) {
        var session = authorize(root, task);
        synchronized (session) {
            return view(find(root, task, lookup), session);
        }
    }

    @Override
    public List<View> list(Path root, String task) {
        var session = authorize(root, task);
        synchronized (session) {
            return runs.getOrDefault(projects.requireOpenRoot(root), List.of()).stream()
                    .filter(r -> task == null || task.equals(r.task))
                    .map(run -> view(run, session))
                    .toList();
        }
    }

    @Override
    public boolean cancel(Path root, String task, String operation) {
        authorize(root, task);
        return find(root, task, new OperationLookup(operation, null)).handle.cancel();
    }

    @Override
    public TranscriptPage transcript(
            Path root, String task, OperationLookup lookup, int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 1024)
            throw new IllegalArgumentException("Invalid transcript page");
        var result = get(root, task, lookup).result();
        var events = result == null ? List.<GuestTests.TranscriptEvent>of() : result.transcript();
        if (offset > events.size()) throw new IllegalArgumentException("Offset exceeds transcript");
        int end = (int) Math.min((long) offset + limit, events.size());
        return new TranscriptPage(
                result == null ? find(root, task, lookup).runId : result.runId(),
                offset,
                end,
                events.size(),
                events.subList(offset, end));
    }

    @Override
    public void shutdown(Path root, String task, String operation, boolean discard) {
        var session = authorize(root, task);
        var run = find(root, task, new OperationLookup(operation, null));
        if (!run.settled.isDone())
            throw new AutomationException(
                    AutomationFailure.Code.BUSY,
                    "Wait for test worker termination before recovery");
        if (task == null)
            try (var lease = projects.enterManual(root)) {
                closeRuntime(run, discard);
            }
        else {
            OperationHandle<AutomationOutcome> handle;
            synchronized (session) {
                authorize(root, task);
                handle =
                        session.submit(
                                session.snapshot().task(),
                                "Guest test cleanup",
                                () -> {
                                    closeRuntime(run, discard);
                                    return new AutomationOutcome(
                                            AutomationOutcome.Kind.SUCCEEDED,
                                            0,
                                            0,
                                            List.of(),
                                            null);
                                });
            }
            try {
                handle.completion().toCompletableFuture().join();
            } catch (CompletionException error) {
                if (error.getCause() instanceof RuntimeException domain) throw domain;
                throw error;
            } finally {
                handle.termination().toCompletableFuture().join();
                authorize(root, task);
            }
        }
    }

    @Override
    public void close() {
        deadlines.shutdownNow();
    }

    private Run find(Path root, String task, OperationLookup lookup) {
        authorize(root, task);
        return runs.getOrDefault(projects.requireOpenRoot(root), List.of()).stream()
                .filter(r -> task == null || task.equals(r.task))
                .filter(r ->
                        lookup.operationId() != null
                                ? r.handle.id().value().equals(lookup.operationId())
                                : r.requestId.equals(lookup.clientRequestId()))
                .reduce((first, last) -> last)
                .orElseThrow(() ->
                        new AutomationException(
                                AutomationFailure.Code.OPERATION_NOT_FOUND,
                                "Test operation not found in current authority"));
    }

    private static View view(Run run, AutomationSession currentSession) {
        boolean done = run.settled.isDone();
        var snapshot = run.handle.snapshot();
        if (!done
                && (snapshot.state() == OperationState.SUCCEEDED
                        || snapshot.state() == OperationState.FAILED
                        || snapshot.state() == OperationState.CANCELLED))
            snapshot =
                    new OperationSnapshot(
                            snapshot.id(),
                            OperationState.RUNNING,
                            snapshot.updatedAt(),
                            snapshot.summary());
        var result =
                done
                        ? run.result
                        : run.transcript == null
                                ? null
                                : run.transcript.result(
                                        run.runId,
                                        run.buildId,
                                        run.handle.id().value(),
                                        run.requestId,
                                        GuestTests.Completion.running,
                                        null);
        var current = currentSession.snapshot().runtimeObservation();
        return new View(
                snapshot,
                run.requestId,
                run.runId,
                done,
                run.progress,
                result,
                current,
                run.runtime != null
                        && currentSession.runtimeAttached()
                        && Objects.equals(current.sessionId(), run.runtime.sessionId()));
    }

    private static final class Run {
        final Path root;
        final String task, requestId, runId = UUID.randomUUID().toString();
        final Request request;
        final GuestTests.Target target;
        final AutomationSession session;
        final TaskIdentity identity;
        OperationHandle<AutomationOutcome> handle;
        ManualLease lease;
        volatile HeadlessGateway.Session runtime;
        volatile GuestTranscript transcript;
        volatile GuestTests.RunResult result;
        volatile String buildId;
        volatile long completedFrames;
        volatile TrackedOperation.Progress progress;
        volatile boolean timedOut, attached;
        final CompletableFuture<Void> settled = new CompletableFuture<>();

        Run(
                Path root,
                String task,
                String requestId,
                Request request,
                GuestTests.Target target,
                AutomationSession session,
                TaskIdentity identity) {
            this.root = root;
            this.task = task;
            this.requestId = requestId;
            this.request = request;
            this.target = target;
            this.session = session;
            this.identity = identity;
            progress = new TrackedOperation.Progress(request.maxFrames(), 0L);
        }
    }
}
