package p.studio.app.runtime;

import static p.studio.app.runtime.HeadlessWire.*;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import p.studio.api.automation.*;
import p.studio.core.runtime.HeadlessGateway;

/** One supervised process, bounded JSONL, no retry/replay and no simulated-time clock. */
final class HeadlessProcessSession implements HeadlessGateway.Session {
    private final Process process;
    private final ObjectMapper mapper;
    private final HeadlessLimits limits;
    private final String buildId;
    private volatile String sessionId;
    private volatile JsonNode hello;
    private volatile RuntimeObservation observed;
    private Path cartridge;
    private Path projectRoot;
    private Path selectedImage;
    private boolean memcardEnabled;
    private final CompletableFuture<JsonNode> greeting = new CompletableFuture<>();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Set<ProcessHandle> descendants = ConcurrentHashMap.newKeySet();
    private final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
    private final ExecutorService writer =
            Executors.newSingleThreadExecutor(
                    Thread.ofPlatform().daemon().name("headless-writer").factory());
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("headless-supervisor").factory());
    private final ReentrantLock work = new ReentrantLock();
    private final AtomicBoolean dead = new AtomicBoolean();
    private final AtomicReference<Pending> advance = new AtomicReference<>();
    private final Deque<String> stderr = new ArrayDeque<>();
    private volatile boolean closing;
    private boolean logReadEnabled;
    private CompletableFuture<TaskTools.HeadlessReply> shutdown;
    private java.util.concurrent.Callable<?> bootAdmission = () -> null;

    void bootAdmission(java.util.concurrent.Callable<?> admission) {
        bootAdmission = java.util.Objects.requireNonNull(admission);
    }

    HeadlessProcessSession(
            Process process, ObjectMapper source, HeadlessLimits limits, String buildId) {
        this.process = process;
        this.limits = limits;
        this.buildId = buildId;
        observed = RuntimeObservation.unknown(null, buildId);
        mapper =
                source.copy()
                        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        mapper.getFactory()
                .setStreamReadConstraints(
                        StreamReadConstraints.builder()
                                .maxStringLength(limits.maxResponseBytes())
                                .build());
        timer.scheduleAtFixedRate(
                () -> {
                    if (process.isAlive()) process.descendants().forEach(descendants::add);
                },
                0,
                20,
                TimeUnit.MILLISECONDS);
        io.execute(this::readOutput);
        io.execute(this::readErrors);
        process.onExit()
                .thenRun(() -> {
                    if (!closing) abort("Headless process exited");
                });
    }

    void initializeAndBoot(Path cartridge) throws Exception {
        initializeAndBoot(cartridge, cartridge, false, Map.of());
    }

    void initializeAndBoot(
            Path cartridge, Path projectRoot, boolean memcard, Map<String, Object> options)
            throws Exception {
        initializeAndBoot(
                cartridge,
                projectRoot,
                memcard,
                options,
                projectRoot.resolve(".studio/memcard.pmc"));
    }

    void initializeAndBoot(
            Path cartridge,
            Path projectRoot,
            boolean memcard,
            Map<String, Object> options,
            Path selectedImage)
            throws Exception {
        initializeAndBoot(cartridge, projectRoot, memcard, options, selectedImage, false);
    }

    void initializeAndBoot(
            Path cartridge,
            Path projectRoot,
            boolean memcard,
            Map<String, Object> options,
            Path selectedImage,
            boolean logRead)
            throws Exception {
        this.cartridge = cartridge;
        this.projectRoot = projectRoot;
        this.selectedImage = selectedImage;
        JsonNode bootOptions = mapper.valueToTree(options);
        HeadlessMemcard.boot(mapper, cartridge, bootOptions);
        long deadline =
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.handshakeTimeoutMs());
        hello = await(greeting, limits.handshakeTimeoutMs());
        version(hello.path("protocolVersion"));
        text(hello, "runtimeVersion");
        var required = new HashSet<>(CAPABILITIES);
        if (logRead) {
            requireLogProtocol(hello.path("protocolVersion"));
            required.addAll(Set.of("log_read", "structured_logs_v1"));
        }
        if (memcard) {
            required.add("memcard");
        }
        capabilities(hello.path("capabilities"), required);
        var expected = mapper.valueToTree(limits);
        for (var fields = expected.fieldNames(); fields.hasNext(); ) {
            String field = fields.next();
            if (count(hello.path("limits"), field) != expected.path(field).longValue())
                throw new AutomationException(
                        AutomationFailure.Code.RUNTIME_INCOMPATIBLE,
                        "Runtime limits do not match launch configuration");
        }
        var init = mapper.createObjectNode();
        init.putObject("protocolVersion").put("major", 2).put("minor", 0);
        init.set("requiredCapabilities", mapper.valueToTree(required));
        var negotiated = request("initialize", init, null, remaining(deadline));
        version(negotiated.path("protocolVersion"));
        if (logRead) requireLogProtocol(negotiated.path("protocolVersion"));
        capabilities(negotiated.path("capabilities"), required);
        logReadEnabled = logRead;
        memcardEnabled = memcard;
        updateObservation(value ->
                value.transition(
                        RuntimeObservation.Lifecycle.UNKNOWN,
                        "initialize",
                        Map.of(
                                "runtimeVersion",
                                text(hello, "runtimeVersion"),
                                "limits",
                                mapper.convertValue(hello.path("limits"), Object.class),
                                "capabilities",
                                mapper.convertValue(hello.path("capabilities"), Object.class))));
        try {
            observeState(boot(bootOptions), RuntimeObservation.Lifecycle.BOOTED, "boot");
        } catch (AutomationException failure) {
            rememberFailure("boot", failure.failure());
            throw observedFailure(failure);
        }
    }

    private static AutomationException incompatibleMemcard() {
        return new AutomationException(
                AutomationFailure.Code.RUNTIME_INCOMPATIBLE,
                "Configured runtime requires protocol 2.0 and memcard capability");
    }

    private JsonNode boot(JsonNode options) throws Exception {
        bootAdmission.call();
        var params = HeadlessMemcard.boot(mapper, cartridge, options);
        if (options.has("memcard")) {
            if (!memcardEnabled) throw incompatibleMemcard();
            observeMemcard(
                    request(
                            "memcard_mount",
                            HeadlessMemcard.mount(
                                    mapper, projectRoot, options.path("memcard"), selectedImage),
                            null,
                            limits.callTimeoutMs()),
                    "memcard_mount");
        }
        if (options.has("memcardChoice") && !memcardEnabled) throw incompatibleMemcard();
        return request("boot", params, null, limits.callTimeoutMs());
    }

    private static void requireLogProtocol(JsonNode protocolVersion) {
        HeadlessWire.version(protocolVersion);
    }

    @Override
    public String sessionId() {
        return sessionId;
    }

    @Override
    public RuntimeObservation observation() {
        return observed;
    }

    @Override
    public long maxFramesPerAdvance() {
        return limits.maxFrames();
    }

    @Override
    public GuestTests.LogPage logs(java.math.BigInteger afterSequence, int limit) throws Exception {
        if (!logReadEnabled)
            throw new AutomationException(
                    AutomationFailure.Code.RUNTIME_INCOMPATIBLE, "log_read was not negotiated");
        if (limit < 1
                || limit > 1024
                || afterSequence != null
                        && (afterSequence.signum() < 0 || afterSequence.bitLength() > 64))
            throw new IllegalArgumentException("Invalid native log cursor/limit");
        if (!work.tryLock())
            throw new AutomationException(AutomationFailure.Code.BUSY, "Headless operation active");
        try {
            if (closing)
                throw new AutomationException(
                        AutomationFailure.Code.BUSY, "Headless shutdown active");
            var params = mapper.createObjectNode().put("limit", limit);
            if (afterSequence == null) params.putNull("afterSequence");
            else params.put("afterSequence", afterSequence);
            return HeadlessWire.logs(
                    request("get_logs", params, null, limits.callTimeoutMs()),
                    sessionId,
                    afterSequence,
                    limit);
        } catch (AutomationException failure) {
            invalidateMalformed(failure);
            rememberFailure("get_logs", failure.failure());
            throw observedFailure(failure);
        } finally {
            work.unlock();
        }
    }

    long pid() {
        return process.pid();
    }

    boolean alive() {
        return process.isAlive() || descendants.stream().anyMatch(ProcessHandle::isAlive);
    }

    @Override
    public TaskTools.HeadlessReply call(TaskTools.HeadlessAction action, Map<String, Object> input)
            throws Exception {
        if (action == TaskTools.HeadlessAction.SHUTDOWN)
            return await(stop(input).toCompletableFuture(), limits.shutdownTimeoutMs() + 1000);
        if (!work.tryLock())
            throw new AutomationException(AutomationFailure.Code.BUSY, "Headless operation active");
        try {
            if (closing)
                throw new AutomationException(
                        AutomationFailure.Code.BUSY, "Headless shutdown active");
            String command =
                    switch (action) {
                        case BOOT -> "boot";
                        case RESET -> "reset";
                        case SET_INPUT -> "set_input";
                        case CLEAR_INPUT -> "clear_input";
                        case CAPTURE -> "capture";
                        case STATE -> "get_state";
                        case FAULT -> "get_fault";
                        case MEMCARD_STATE -> "get_memcard_state";
                        case MEMCARD_MOUNT -> "memcard_mount";
                        case MEMCARD_UNMOUNT -> "memcard_unmount";
                        case MEMCARD_RECONCILE -> "memcard_reconcile";
                        case MEMCARD_CONTINUE_IN_MEMORY -> "memcard_continue_in_memory";
                        default ->
                                throw new IllegalArgumentException(
                                        "Use lifecycle methods for boot/shutdown");
                    };
            boolean memcardAction = action.name().startsWith("MEMCARD_");
            if (memcardAction && !memcardEnabled) throw incompatibleMemcard();
            JsonNode params = mapper.valueToTree(input);
            if (action == TaskTools.HeadlessAction.MEMCARD_MOUNT)
                params = HeadlessMemcard.mount(mapper, projectRoot, params, selectedImage);
            if (action == TaskTools.HeadlessAction.RESET) {
                params = HeadlessMemcard.teardown(mapper, input);
                if (!input.isEmpty() && !memcardEnabled) throw incompatibleMemcard();
            }
            var result =
                    action == TaskTools.HeadlessAction.BOOT
                            ? boot(params)
                            : request(command, params, null, limits.callTimeoutMs());
            var values = new LinkedHashMap<String, Object>();
            values.put("sessionId", sessionId);
            values.put("buildId", buildId);
            CanonicalCapture capture = null;
            switch (action) {
                case CAPTURE -> {
                    var frame = capture(result, sessionId, buildId);
                    capture = frame;
                    updateObservation(value -> value.withCapture(frame));
                }
                case STATE, RESET, BOOT -> {
                    observeState(
                            result,
                            action == TaskTools.HeadlessAction.RESET
                                    ? RuntimeObservation.Lifecycle.UNBOOTED
                                    : action == TaskTools.HeadlessAction.BOOT
                                            ? RuntimeObservation.Lifecycle.BOOTED
                                            : currentLifecycle(),
                            command);
                    values.put("state", mapper.convertValue(result, Object.class));
                    values.put("runtimeVersion", text(hello, "runtimeVersion"));
                    values.put("limits", mapper.convertValue(hello.path("limits"), Object.class));
                    values.put(
                            "capabilities",
                            mapper.convertValue(hello.path("capabilities"), Object.class));
                    if (memcardEnabled && action == TaskTools.HeadlessAction.RESET)
                        observeMemcard(result.path("memcard"), command);
                }
                case FAULT -> {
                    fault(result);
                    values.put("fault", mapper.convertValue(result, Object.class));
                    updateObservation(value ->
                            value.transition(
                                    value.lifecycle(),
                                    command,
                                    p.studio.utilities.json.ImmutableJson.fields(
                                            "fault", mapper.convertValue(result, Object.class))));
                }
                case MEMCARD_STATE,
                        MEMCARD_MOUNT,
                        MEMCARD_UNMOUNT,
                        MEMCARD_RECONCILE,
                        MEMCARD_CONTINUE_IN_MEMORY -> {
                    observeMemcard(result, command);
                    values.put("memcard", mapper.convertValue(result, Object.class));
                }
                default -> {
                    if (!result.isObject()) throw invalid("Invalid acknowledgement");
                }
            }
            values.put("observation", observed);
            return new TaskTools.HeadlessReply(values, capture);
        } catch (AutomationException failure) {
            invalidateMalformed(failure);
            rememberFailure(action.name(), failure.failure());
            throw observedFailure(failure);
        } finally {
            work.unlock();
        }
    }

    @Override
    public AutomationOutcome advance(long frames, Consumer<TrackedOperation.Progress> progress)
            throws Exception {
        if (frames < 0 || frames > limits.maxFrames())
            throw new AutomationException(
                    AutomationFailure.Code.LIMIT_EXCEEDED,
                    "Requested frames exceed effective limit");
        if (!work.tryLock())
            throw new AutomationException(AutomationFailure.Code.BUSY, "Headless operation active");
        boolean interrupted = false;
        try {
            if (closing)
                throw new AutomationException(
                        AutomationFailure.Code.BUSY, "Headless shutdown active");
            updateObservation(value -> value.beginAdvance(frames));
            var item = new Pending("advance", frames, progress);
            advance.set(item);
            send(item, mapper.createObjectNode().put("frames", frames));
            JsonNode result;
            try {
                result = await(item.result, limits.callTimeoutMs());
            } catch (InterruptedException cancelled) {
                interrupted = true;
                cancel();
                result = awaitUninterruptibly(item.result, limits.shutdownTimeoutMs());
            } catch (TimeoutException timedOut) {
                cancel();
                try {
                    awaitUninterruptibly(item.result, limits.shutdownTimeoutMs());
                } catch (Exception ignored) {
                }
                var failure = infrastructure("Headless advance deadline exceeded", "deadline");
                abort(failure.failure());
                throw failure;
            }
            long requested = count(result, "requested"), completed = count(result, "completed");
            final JsonNode nativeResult = result;
            if (requested != frames || completed > frames || completed < item.completed)
                throw invalid("Inconsistent final progress");
            updateObservation(
                    value -> value.withProgress(new TrackedOperation.Progress(frames, completed)));
            progress.accept(new TrackedOperation.Progress(frames, completed));
            updateObservation(value ->
                    value.transition(
                            value.lifecycle(),
                            "advance",
                            Map.of("advance", mapper.convertValue(nativeResult, Object.class))));
            var diagnostics = new ArrayList<String>();
            var kind =
                    switch (text(result, "stop")) {
                        case "completed" -> {
                            if (completed != frames) throw invalid("Incomplete completed result");
                            yield AutomationOutcome.Kind.SUCCEEDED;
                        }
                        case "canceled" -> AutomationOutcome.Kind.CANCELLED;
                        case "terminated" -> AutomationOutcome.Kind.TERMINATED;
                        case "action_required" -> {
                            if (!memcardEnabled) throw invalid("Unnegotiated memcard outcome");
                            yield AutomationOutcome.Kind.ACTION_REQUIRED;
                        }
                        case "faulted" -> {
                            fault(result.path("fault"));
                            if (result.path("fault").isNull()) throw invalid("Missing fault");
                            updateObservation(value ->
                                    value.transition(
                                            value.lifecycle(),
                                            "advance",
                                            Map.of(
                                                    "fault",
                                                    mapper.convertValue(
                                                            nativeResult.path("fault"),
                                                            Object.class))));
                            diagnostics.add(result.path("fault").toString());
                            yield AutomationOutcome.Kind.GUEST_FAULT;
                        }
                        case "host_error" -> {
                            error(result.path("error"));
                            updateObservation(value ->
                                    value.transition(
                                            value.lifecycle(),
                                            "advance",
                                            Map.of(
                                                    "error",
                                                    mapper.convertValue(
                                                            nativeResult.path("error"),
                                                            Object.class))));
                            diagnostics.add(result.path("error").toString());
                            yield AutomationOutcome.Kind.INFRASTRUCTURE_FAILURE;
                        }
                        default -> throw invalid("Unknown advance stop");
                    };
            CanonicalCapture captured = null;
            if (!closing) {
                try {
                    var frame =
                            capture(
                                    request(
                                            "capture",
                                            mapper.createObjectNode(),
                                            null,
                                            limits.callTimeoutMs()),
                                    sessionId,
                                    buildId);
                    captured = frame;
                    updateObservation(value -> value.withCapture(frame));
                } catch (AutomationException noFrame) {
                    if (noFrame.failure().code() != AutomationFailure.Code.NO_FRAME_AVAILABLE
                            && !closing
                            && kind != AutomationOutcome.Kind.INFRASTRUCTURE_FAILURE
                            && kind != AutomationOutcome.Kind.GUEST_FAULT
                            && kind != AutomationOutcome.Kind.ACTION_REQUIRED) throw noFrame;
                    invalidateMalformed(noFrame);
                    updateObservation(value -> value.unavailable("capture", noFrame.failure()));
                }
            }
            inspectAfterAdvance(kind == AutomationOutcome.Kind.ACTION_REQUIRED);
            if (kind != AutomationOutcome.Kind.SUCCEEDED
                    && kind != AutomationOutcome.Kind.CANCELLED)
                updateObservation(RuntimeObservation::markCaptureStale);
            synchronized (stderr) {
                diagnostics.addAll(stderr);
                stderr.clear();
            }
            return new AutomationOutcome(
                    kind, requested, completed, diagnostics, captured, Map.of(), observed);
        } catch (TimeoutException timeout) {
            var failure = infrastructure("Cancellation deadline exceeded", "deadline");
            abort(failure.failure());
            throw failure;
        } catch (AutomationException failure) {
            invalidateMalformed(failure);
            rememberFailure("advance", failure.failure());
            throw observedFailure(failure);
        } finally {
            advance.set(null);
            work.unlock();
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @Override
    public void cancel() {
        var target = advance.get();
        if (target == null
                || target.result.isDone()
                || !target.cancelled.compareAndSet(false, true)
                || dead.get()) return;
        var cancel = new Pending("cancel", null, null);
        try {
            send(cancel, mapper.createObjectNode().put("targetRequestId", target.id));
            timer.schedule(
                    () -> {
                        if (!target.result.isDone() || !cancel.result.isDone())
                            abort("Runtime did not stop after cancellation");
                    },
                    limits.shutdownTimeoutMs(),
                    TimeUnit.MILLISECONDS);
        } catch (RuntimeException lost) {
            // A concurrent crash may close the writer/timer. Fail the pending operation,
            // but do not prevent the authority owner from awaiting shutdown and cleanup.
            abort("Headless session lost during cancellation");
        }
    }

    @Override
    public CompletionStage<Void> shutdown() {
        return stop(Map.of()).thenApply(ignored -> null);
    }

    @Override
    public CompletionStage<Void> shutdown(boolean discardUnsaved) {
        return stop(discardUnsaved
                        ? Map.of("discardUnsaved", true, "pendingWrites", "cancel")
                        : Map.of())
                .thenApply(ignored -> null);
    }

    @Override
    public synchronized CompletionStage<TaskTools.HeadlessReply> stop(Map<String, Object> policy) {
        var params = HeadlessMemcard.teardown(mapper, policy);
        if (!policy.isEmpty() && !memcardEnabled)
            return CompletableFuture.failedFuture(incompatibleMemcard());
        if (shutdown != null) {
            // The first forced shutdown reports infrastructure failure. An explicit human
            // retry may acknowledge completed cleanup, but never releases a living process.
            if (!shutdown.isCompletedExceptionally()) return shutdown;
            if (dead.get() && !alive())
                return CompletableFuture.completedFuture(terminatedReply("cleanup_confirmed"));
            // A native refusal leaves this channel usable for an explicit retry.
            if (closing) return shutdown;
        }
        closing = true;
        shutdown =
                CompletableFuture.supplyAsync(() -> {
                    long deadline =
                            System.nanoTime()
                                    + TimeUnit.MILLISECONDS.toNanos(limits.shutdownTimeoutMs());
                    try {
                        if (!dead.get()) {
                            var response = request("shutdown", params, null, remaining(deadline));
                            if (!response.path("closed").isBoolean()
                                    || !response.path("closed").booleanValue())
                                throw invalid("Missing shutdown acknowledgement");
                            if (memcardEnabled)
                                observeMemcard(response.path("memcard"), "shutdown");
                            if (!process.waitFor(remaining(deadline), TimeUnit.MILLISECONDS))
                                throw new TimeoutException();
                            terminate();
                            if (alive())
                                throw infrastructure(
                                        "Owned runtime process tree did not terminate");
                            var values = new LinkedHashMap<String, Object>();
                            values.put("sessionId", sessionId);
                            values.putAll(
                                    mapper.convertValue(
                                            response,
                                            new com.fasterxml.jackson.core.type.TypeReference<
                                                    Map<String, Object>>() {}));
                            updateObservation(value ->
                                    value.transition(
                                            RuntimeObservation.Lifecycle.TERMINATED,
                                            "shutdown",
                                            Map.of(
                                                    "shutdown",
                                                    mapper.convertValue(response, Object.class),
                                                    "processTreeTerminated",
                                                    true)));
                            values.put("buildId", buildId);
                            values.put("observation", observed);
                            return new TaskTools.HeadlessReply(values, null);
                        }
                        terminate();
                        if (alive())
                            throw infrastructure("Owned runtime process tree did not terminate");
                        return terminatedReply("cleanup_confirmed");
                    } catch (AutomationException refusal) {
                        rememberFailure("shutdown", refusal.failure());
                        if (refusal.failure().code() == AutomationFailure.Code.MEMCARD_ERROR) {
                            closing = false;
                            throw new CompletionException(observedFailure(refusal));
                        }
                        abort(refusal.failure());
                        throw new CompletionException(observedFailure(refusal));
                    } catch (Exception failure) {
                        var cause =
                                infrastructure(
                                        "Headless shutdown failed; save publication outcome unknown",
                                        "cleanup");
                        rememberFailure("shutdown", cause.failure());
                        abort(cause.failure());
                        throw cause;
                    }
                });
        return shutdown;
    }

    private JsonNode request(
            String command,
            JsonNode params,
            Consumer<TrackedOperation.Progress> observer,
            long timeout)
            throws Exception {
        var item = new Pending(command, null, observer);
        send(item, params);
        try {
            return await(item.result, timeout);
        } catch (InterruptedException interrupted) {
            if (Set.of("get_logs", "get_state", "get_fault", "capture", "get_memcard_state")
                    .contains(command)) {
                // Complete an already sent read before cooperative cancellation. It cannot
                // mutate the guest; losing this response is never a reason to replay advance.
                try {
                    awaitUninterruptibly(item.result, timeout);
                } finally {
                    Thread.currentThread().interrupt();
                }
                throw interrupted;
            }
            abort("Headless request interrupted");
            Thread.currentThread().interrupt();
            throw infrastructure("Headless request interrupted");
        } catch (TimeoutException exceeded) {
            if (!command.equals("shutdown") && !command.equals("initialize") && !dead.get()) {
                closing = true;
                try {
                    var stop = new Pending("shutdown", null, null);
                    send(stop, mapper.createObjectNode());
                    awaitUninterruptibly(stop.result, limits.shutdownTimeoutMs());
                } catch (Exception ignored) {
                    /* Deadline escalation below always invalidates this process. */
                }
            }
            var failure = infrastructure("Headless request deadline exceeded", "deadline");
            abort(failure.failure());
            throw failure;
        }
    }

    private synchronized void send(Pending item, JsonNode params) {
        if (dead.get())
            throw infrastructure("Headless session lost; create a new session explicitly");
        if (closing && Set.of("get_state", "get_memcard_state", "capture").contains(item.command))
            throw new AutomationException(
                    AutomationFailure.Code.BUSY, "Observation unavailable during shutdown");
        updateObservation(value ->
                value.withContext(
                        Map.of("runtimeRequestId", item.id, "runtimeCommand", item.command)));
        if (item.frames != null)
            updateObservation(value -> value.withContext(Map.of("advanceRequestId", item.id)));
        var envelope =
                mapper.createObjectNode().put("requestId", item.id).put("command", item.command);
        envelope.set("params", params);
        final byte[] bytes;
        try {
            bytes = mapper.writeValueAsBytes(envelope);
        } catch (IOException invalid) {
            throw new IllegalArgumentException(invalid);
        }
        if (bytes.length > limits.maxCommandBytes())
            throw new AutomationException(
                    AutomationFailure.Code.LIMIT_EXCEEDED, "Command exceeds runtime message limit");
        item.params = params;
        pending.put(item.id, item);
        try {
            writer.execute(() -> {
                try {
                    process.getOutputStream().write(bytes);
                    process.getOutputStream().write('\n');
                    process.getOutputStream().flush();
                } catch (IOException failed) {
                    abort("Headless stdin closed");
                }
            });
        } catch (RejectedExecutionException closed) {
            abort("Headless writer closed");
            throw infrastructure("Headless writer closed");
        }
    }

    private void readOutput() {
        var wire =
                mapper.reader()
                        .with(
                                com.fasterxml.jackson.core.JsonParser.Feature
                                        .STRICT_DUPLICATE_DETECTION)
                        .with(
                                com.fasterxml.jackson.databind.DeserializationFeature
                                        .FAIL_ON_TRAILING_TOKENS);
        try (var input = new BufferedInputStream(process.getInputStream())) {
            var bytes = new ByteArrayOutputStream();
            int next;
            while ((next = input.read()) != -1) {
                if (next == '\n') {
                    byte[] line = bytes.toByteArray();
                    bytes.reset();
                    String json =
                            StandardCharsets.UTF_8
                                    .newDecoder()
                                    .decode(java.nio.ByteBuffer.wrap(line))
                                    .toString();
                    receive(wire.readTree(json));
                } else {
                    if (bytes.size() >= limits.maxResponseBytes())
                        throw invalid("Response exceeds limit");
                    bytes.write(next);
                }
            }
            if (bytes.size() != 0) throw invalid("Truncated JSONL response");
            if (!closing || !pending.isEmpty()) abort("Headless stdout closed");
        } catch (Exception failure) {
            var cause =
                    failure instanceof AutomationException domain
                            ? domain.failure()
                            : new AutomationFailure(
                                    AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                                    "Malformed or lost headless output",
                                    Map.of(),
                                    Map.of(
                                            "failureKind",
                                            failure
                                                                    instanceof
                                                                    com.fasterxml.jackson.core
                                                                            .JsonProcessingException
                                                            || failure
                                                                    instanceof
                                                                    java.nio.charset
                                                                            .CharacterCodingException
                                                    ? "protocol"
                                                    : "transport"));
            abort(cause);
        }
    }

    private void receive(JsonNode message) {
        process.descendants().forEach(descendants::add);
        if (message == null || !message.isObject()) throw invalid("Expected object");
        if (sessionId == null) {
            if (!text(message, "type").equals("hello")) throw invalid("Expected hello");
            sessionId = text(message, "sessionId");
            updateObservation(value -> RuntimeObservation.unknown(sessionId, buildId));
            greeting.complete(message);
            return;
        }
        if (!text(message, "sessionId").equals(sessionId)) throw invalid("Wrong session identity");
        var item = pending.get(text(message, "requestId"));
        if (item == null) throw invalid("Uncorrelated response");
        if (text(message, "type").equals("progress")) {
            long requested = count(message, "requested"), completed = count(message, "completed");
            if (item.frames == null
                    || requested != item.frames
                    || completed < item.completed
                    || completed > requested) throw invalid("Invalid progress");
            item.completed = completed;
            updateObservation(value ->
                    value.withProgress(new TrackedOperation.Progress(requested, completed)));
            item.observer.accept(new TrackedOperation.Progress(requested, completed));
            return;
        }
        if (!text(message, "type").equals("response")
                || message.has("result") == message.has("error"))
            throw invalid("Invalid response envelope");
        if (message.has("error")) {
            var error = message.path("error");
            error(error);
            var code =
                    switch (text(error, "code")) {
                        case "no_frame_available" -> AutomationFailure.Code.NO_FRAME_AVAILABLE;
                        case "busy", "already_booted" -> AutomationFailure.Code.BUSY;
                        case "not_cancelable" -> AutomationFailure.Code.NOT_CANCELABLE;
                        case "incompatible_version", "unsupported_capability" ->
                                AutomationFailure.Code.RUNTIME_INCOMPATIBLE;
                        case "limit_exceeded", "response_too_large" ->
                                AutomationFailure.Code.LIMIT_EXCEEDED;
                        case "memcard_error" -> {
                            if (!memcardEnabled) throw invalid("Unnegotiated memcard error");
                            text(error.path("details"), "operation");
                            text(error.path("details"), "reason");
                            HeadlessMemcard.state(error.path("details").path("state"));
                            yield AutomationFailure.Code.MEMCARD_ERROR;
                        }
                        default -> AutomationFailure.Code.INFRASTRUCTURE_FAILURE;
                    };
            pending.remove(item.id);
            Map<String, Object> runtimeError =
                    mapper.convertValue(
                            error, new com.fasterxml.jackson.core.type.TypeReference<>() {});
            item.result.completeExceptionally(
                    new AutomationException(
                            new AutomationFailure(
                                    code,
                                    "Runtime "
                                            + error.path("code").asText()
                                            + ": "
                                            + error.path("message").asText(),
                                    runtimeError)));
        } else {
            var result = message.get("result");
            if (item.command.equals("cancel")
                    && (!result.path("requested").isBoolean()
                            || !result.path("requested").booleanValue()
                            || !result.path("targetRequestId")
                                    .equals(item.params.path("targetRequestId"))))
                throw invalid("Invalid cancellation acknowledgement");
            pending.remove(item.id);
            item.result.complete(result);
        }
    }

    private void readErrors() {
        try (var input = process.getErrorStream()) {
            byte[] bytes = new byte[1024];
            int read;
            while ((read = input.read(bytes)) != -1)
                synchronized (stderr) {
                    stderr.addLast(new String(bytes, 0, read, StandardCharsets.UTF_8));
                    while (stderr.size() > 32) stderr.removeFirst();
                }
        } catch (IOException ignored) {
        }
    }

    void abort(String message) {
        abort(
                new AutomationFailure(
                        AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                        message,
                        Map.of(),
                        Map.of("failureKind", "transport")));
    }

    private void abort(AutomationFailure cause) {
        if (dead.compareAndSet(false, true)) {
            updateObservation(value ->
                    value.transition(
                            RuntimeObservation.Lifecycle.LOST, "process_supervisor", Map.of()));
            terminate();
            greeting.completeExceptionally(new AutomationException(cause));
            pending.values()
                    .forEach(item ->
                            item.result.completeExceptionally(new AutomationException(cause)));
            pending.clear();
        } else terminate();
    }

    private void terminate() {
        dead.set(true);
        process.descendants().forEach(descendants::add);
        descendants.forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        writer.shutdownNow();
        timer.shutdownNow();
        io.shutdown();
        // Killing first unblocks pipe IO; closing a writer before kill can wait on its blocked
        // monitor.
        try {
            process.waitFor(1000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        descendants.forEach(handle -> {
            if (handle.isAlive()) handle.destroyForcibly();
        });
        for (var handle : descendants) {
            try {
                handle.onExit().get(1000, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                /* A failed cleanup is surfaced by shutdown below. */
            }
        }
        if (!process.isAlive()) {
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
            }
        }
    }

    private void invalidateMalformed(AutomationException failure) {
        if ("protocol".equals(failure.failure().details().get("failureKind")))
            abort(failure.failure());
    }

    private static AutomationException infrastructure(String message) {
        return infrastructure(message, "transport");
    }

    private static AutomationException infrastructure(String message, String kind) {
        return new AutomationException(
                new AutomationFailure(
                        AutomationFailure.Code.INFRASTRUCTURE_FAILURE,
                        message,
                        Map.of(),
                        Map.of("failureKind", kind)));
    }

    private RuntimeObservation.Lifecycle currentLifecycle() {
        return observed.lifecycle() == RuntimeObservation.Lifecycle.UNBOOTED
                ? RuntimeObservation.Lifecycle.UNBOOTED
                : RuntimeObservation.Lifecycle.GUEST_OBSERVED;
    }

    private void observeState(
            JsonNode result, RuntimeObservation.Lifecycle lifecycle, String source) {
        state(result);
        updateObservation(value ->
                value.transition(
                        lifecycle,
                        source,
                        Map.of("state", mapper.convertValue(result, Object.class))));
    }

    private void observeMemcard(JsonNode result, String source) {
        HeadlessMemcard.state(result);
        updateObservation(value ->
                value.transition(
                        value.lifecycle(),
                        source,
                        Map.of("memcard", mapper.convertValue(result, Object.class))));
    }

    private void rememberFailure(String source, AutomationFailure failure) {
        var facts = new LinkedHashMap<String, Object>();
        if (!failure.runtimeError().isEmpty()) {
            facts.put("error", failure.runtimeError());
            var details = failure.runtimeError().get("details");
            if (details instanceof Map<?, ?> detail && detail.get("state") instanceof Map<?, ?>)
                facts.put("memcard", detail.get("state"));
        } else
            facts.put(
                    "consumerFailure",
                    Map.of(
                            "code",
                            failure.code().name(),
                            "message",
                            failure.message(),
                            "details",
                            failure.details()));
        updateObservation(value -> value.transition(value.lifecycle(), source, facts));
    }

    private AutomationException observedFailure(AutomationException failure) {
        var original = failure.failure();
        return new AutomationException(
                new AutomationFailure(
                        original.code(),
                        original.message(),
                        original.runtimeError(),
                        original.details(),
                        observed));
    }

    private void inspectAfterAdvance(boolean mediaRequired) {
        if (closing) {
            var failure =
                    new AutomationFailure(
                            AutomationFailure.Code.BUSY,
                            "Session shutdown is in progress",
                            Map.of(),
                            Map.of("failureKind", "observation", "phase", "shutdown"));
            updateObservation(value -> value.unavailable("get_state", failure));
            if (mediaRequired)
                updateObservation(value -> value.unavailable("get_memcard_state", failure));
            return;
        }
        try {
            observeState(
                    request("get_state", mapper.createObjectNode(), null, limits.callTimeoutMs()),
                    currentLifecycle(),
                    "get_state");
        } catch (Exception failure) {
            inspectionFailed("get_state", failure);
        }
        if (mediaRequired) {
            try {
                observeMemcard(
                        request(
                                "get_memcard_state",
                                mapper.createObjectNode(),
                                null,
                                limits.callTimeoutMs()),
                        "get_memcard_state");
            } catch (Exception failure) {
                inspectionFailed("get_memcard_state", failure);
            }
        }
    }

    private void inspectionFailed(String source, Exception failure) {
        if (failure instanceof AutomationException domain) {
            invalidateMalformed(domain);
            updateObservation(value -> value.unavailable(source, domain.failure()));
        } else
            updateObservation(value ->
                    value.unavailable(
                            source,
                            infrastructure("Observation unavailable", "observation").failure()));
    }

    private TaskTools.HeadlessReply terminatedReply(String source) {
        updateObservation(value ->
                value.transition(
                        RuntimeObservation.Lifecycle.TERMINATED,
                        source,
                        Map.of("processTreeTerminated", true)));
        return new TaskTools.HeadlessReply(
                Map.of("sessionId", sessionId, "buildId", buildId, "observation", observed), null);
    }

    private synchronized void updateObservation(
            java.util.function.UnaryOperator<RuntimeObservation> update) {
        var next = update.apply(observed);
        // Progress/state completion can race process exit. A late observation cannot
        // resurrect availability; confirmed cleanup is a separate explicit transition.
        observed =
                dead.get() && next.lifecycle() != RuntimeObservation.Lifecycle.TERMINATED
                        ? next.transition(
                                RuntimeObservation.Lifecycle.LOST, next.source(), Map.of())
                        : next;
    }

    private static <T> T await(CompletableFuture<T> future, long timeout) throws Exception {
        try {
            return future.get(timeout, TimeUnit.MILLISECONDS);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            throw error;
        }
    }

    private static long remaining(long deadline) throws TimeoutException {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) throw new TimeoutException();
        return Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanos));
    }

    private static <T> T awaitUninterruptibly(CompletableFuture<T> future, long timeout)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        while (true) {
            try {
                return await(
                        future,
                        Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
            } catch (InterruptedException ignored) {
                if (System.nanoTime() >= deadline) throw new TimeoutException();
            }
        }
    }

    private static final class Pending {
        final String id = UUID.randomUUID().toString(), command;
        final Long frames;
        final Consumer<TrackedOperation.Progress> observer;
        final CompletableFuture<JsonNode> result = new CompletableFuture<>();
        final AtomicBoolean cancelled = new AtomicBoolean();
        volatile long completed;
        JsonNode params;

        Pending(String command, Long frames, Consumer<TrackedOperation.Progress> observer) {
            this.command = command;
            this.frames = frames;
            this.observer = observer;
        }
    }
}
