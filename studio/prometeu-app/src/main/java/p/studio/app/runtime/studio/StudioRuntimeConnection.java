package p.studio.app.runtime.studio;

import static p.studio.app.runtime.studio.StudioWire.*;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.ByteString;
import java.io.*;
import java.math.BigInteger;
import java.net.Socket;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import p.studio.api.execution.*;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.app.runtime.HeadlessWire;
import p.studio.app.runtime.studio.StudioWire.Reader;
import p.studio.app.runtime.studio.StudioWire.Writer;
import p.studio.core.runtime.*;
import p.studio.runtime.play.PlayProtocol.*;

final class StudioRuntimeConnection implements RuntimeConnection {
    private final Process process;
    private final Socket control, video;
    private final Reader controlReader, videoReader;
    private final Writer writer;
    private final byte[] session;
    private final String programSha256;
    private final boolean debugWireAvailable;
    private final boolean debugWriteAvailable;
    private final boolean cameraObservationAvailable;
    private final Map<String, String> runtimeLogContext;
    private final Consumer<RuntimeDiagnostic> diagnostics;
    private final CompletableFuture<Void> terminalControl = new CompletableFuture<>();
    private final CompletableFuture<Void> terminalLogPublication = new CompletableFuture<>();
    private final AtomicLong terminalObservationDeadline = new AtomicLong();
    private volatile CompletableFuture<Void> terminalDiagnostics =
            CompletableFuture.completedFuture(null);
    private final int width, height;
    private final LatestFramePool frames;
    private final Consumer<RuntimeLogEntry> logs;
    private final ExecutorService executor;
    private final CompletableFuture<Integer> completion = new CompletableFuture<>();
    private final CompletableFuture<Void> stopped = new CompletableFuture<>();
    private final CompletableFuture<Integer> stopOutcome = new CompletableFuture<>();
    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "studio-play-heartbeat");
                t.setDaemon(true);
                return t;
            });
    private final ArrayBlockingQueue<Packet> outgoing = new ArrayBlockingQueue<>(256);
    private final ConcurrentMap<Long, Pending> pending = new ConcurrentHashMap<>();
    private final ConcurrentMap<Long, PendingDebug> pendingDebug = new ConcurrentHashMap<>();
    private final ConcurrentMap<Long, CompletableFuture<CameraPage>> pendingCameras =
            new ConcurrentHashMap<>();
    private final AtomicBoolean closing = new AtomicBoolean(), failed = new AtomicBoolean();
    private final AtomicBoolean pauseAcknowledgementPending = new AtomicBoolean();
    private final AtomicLong epoch = new AtomicLong(1);
    private final AtomicInteger state = new AtomicInteger();
    private volatile Consumer<RuntimeConnection.DebugStop> debugStop = ignored -> {};
    private volatile boolean debugStepping;
    private volatile long lastControl = System.nanoTime();
    private volatile Throwable failure;
    private volatile boolean expectedEnd;
    private volatile long stopRequest;
    private CompletableFuture<Void> stopResult;
    private static final long LOG_POLL_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    private static final long LOG_DRAIN_NANOS = TimeUnit.MILLISECONDS.toNanos(500);
    private static final com.fasterxml.jackson.databind.ObjectReader LOG_JSON =
            new ObjectMapper()
                    .reader()
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Object logMonitor = new Object();
    private final Object workerAdmission = new Object();
    private final AtomicLong requestSequence = new AtomicLong();
    private final AtomicReference<Packet> logOutgoing = new AtomicReference<>();
    private long logReadRequest, drainDeadline, nextLogRead;
    private BigInteger logEpoch, logCursor, finalWatermark;
    private boolean logGap, logFinished, logResponseQueued, logAdmitting;
    private boolean postSealRead, sealedHealthRead;
    private LogHealth logHealth = LogHealth.EMPTY;

    private record Packet(Envelope.Builder envelope) {}

    private static final int START = 3, PAUSE = 4, RESUME = 5, STOP = 6;
    private static final Empty EMPTY = Empty.getDefaultInstance();

    private record Pending(int kind, long deadline, CompletableFuture<Void> result) {}

    private record PendingDebug(
            long epoch,
            long deadline,
            boolean step,
            p.studio.runtime.play.PlayProtocol.DebugResponse.ResultCase expected,
            CompletableFuture<RuntimeConnection.DebugReply> result) {}

    StudioRuntimeConnection(
            Process process,
            Socket control,
            Socket video,
            Reader controlReader,
            Reader videoReader,
            byte[] session,
            int width,
            int height,
            String programSha256,
            String runtimeVersion,
            boolean cameraObservationAvailable,
            Consumer<RuntimeDiagnostic> diagnostics,
            Consumer<RuntimeLogEntry> logs,
            ExecutorService executor)
            throws IOException {
        this.process = process;
        this.control = control;
        this.video = video;
        this.controlReader = controlReader;
        this.videoReader = videoReader;
        this.session = session.clone();
        this.width = width;
        this.height = height;
        this.logs = logs;
        this.executor = executor;
        this.programSha256 = programSha256;
        this.diagnostics = diagnostics;
        this.debugWireAvailable = runtimeVersion.endsWith("+studio-debug-typed-v1");
        this.cameraObservationAvailable = cameraObservationAvailable;
        this.debugWriteAvailable = debugWireAvailable;
        runtimeLogContext = Map.of("runtimeVersion", runtimeVersion);
        writer = new Writer(control.getOutputStream());
        frames = new LatestFramePool(width, height);
        executor.execute(this::writeLoop);
        executor.execute(this::controlLoop);
        executor.execute(this::videoLoop);
        timer.scheduleAtFixedRate(this::heartbeat, 1, 1, TimeUnit.SECONDS);
        nextLogRead = System.nanoTime();
        timer.scheduleAtFixedRate(this::pollLogs, 0, 10, TimeUnit.MILLISECONDS);
        Thread.ofVirtual().name("studio-play-exit-observer").start(this::observeExit);
    }

    private void observeExit() {
        int code = waitForProcessExit();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        // Terminal control and pipe EOF arrive on independent channels.
        if (!failed.get()) {
            try {
                if (code == 0 && stopRequest != 0) {
                    awaitUntil(stopped, deadline);
                } else {
                    awaitUntil(terminalControl, deadline);
                    if (expectedEnd) awaitUntil(stopped, deadline);
                }
            } catch (ExecutionException | TimeoutException missing) {
                fail(new IOException("Runtime exited without terminal confirmation", missing));
            }
        }
        try {
            awaitUntil(
                    CompletableFuture.allOf(terminalDiagnostics, terminalLogPublication), deadline);
        } catch (ExecutionException | TimeoutException ignored) {
            // Terminal publication remains owned by the worker that accepted it.
        }

        synchronized (workerAdmission) {
            closing.set(true);
            state.set(4);
            timer.shutdownNow();
            closeSockets();
            frames.close();
            var abandoned = List.copyOf(pending.values());
            pending.clear();
            var abandonedDebug = List.copyOf(pendingDebug.values());
            pendingDebug.clear();
            var abandonedCameras = List.copyOf(pendingCameras.values());
            pendingCameras.clear();
            executor.execute(() -> {
                var exited = new IOException("Runtime exited");
                for (Pending command : abandoned) command.result().completeExceptionally(exited);
                for (PendingDebug command : abandonedDebug)
                    command.result().completeExceptionally(exited);
                for (var camera : abandonedCameras) camera.completeExceptionally(exited);
                logs.accept(
                        RuntimeLogEntry.named(
                                code == 0 ? ExecutionLogSeverity.INFO : ExecutionLogSeverity.ERROR,
                                code == 0 ? "runtime.stopped" : "runtime.exited",
                                code == 0 ? "Runtime stopped." : "Runtime exit code {code}",
                                Map.of("code", new LogValue("int32", code))));
            });
            executor.shutdown();
        }
        if (!awaitWorkers(deadline)) {
            var unconfirmed = new IOException("Runtime worker cleanup is not confirmed", failure);
            if (failure == null) failure = unconfirmed;
            stopOutcome.completeExceptionally(unconfirmed);
            logs.accept(
                    RuntimeLogEntry.named(
                            ExecutionLogSeverity.ERROR,
                            "runtime.cleanup_unconfirmed",
                            unconfirmed.getMessage(),
                            Map.of()));
            while (!awaitWorkers(Long.MAX_VALUE)) {
                // Keep the execution lease until the owned worker threads return.
            }
        }
        Throwable why = failure;
        if (why == null) {
            completion.complete(code);
            stopOutcome.complete(code);
        } else {
            completion.completeExceptionally(why);
            stopOutcome.completeExceptionally(why);
        }
        stopped.completeExceptionally(
                why == null ? new IOException("Runtime exited before STOPPED") : why);
    }

    private int waitForProcessExit() {
        while (true) {
            try {
                return process.waitFor();
            } catch (InterruptedException interrupted) {
                /* Continue observing the owned child. */
            }
        }
    }

    private boolean awaitWorkers(long deadline) {
        while (true) {
            try {
                long remaining =
                        deadline == Long.MAX_VALUE ? Long.MAX_VALUE : remainingNanos(deadline);
                return executor.awaitTermination(remaining, TimeUnit.NANOSECONDS)
                        && timer.awaitTermination(
                                deadline == Long.MAX_VALUE
                                        ? Long.MAX_VALUE
                                        : remainingNanos(deadline),
                                TimeUnit.NANOSECONDS);
            } catch (InterruptedException interrupted) {
                /* Continue observing worker termination. */
            }
        }
    }

    private void awaitUntil(CompletableFuture<Void> result, long deadline)
            throws ExecutionException, TimeoutException {
        while (true) {
            try {
                result.get(remainingNanos(deadline), TimeUnit.NANOSECONDS);
                return;
            } catch (InterruptedException interrupted) {
                /* The same deadline still applies. */
            }
        }
    }

    @Override
    public CompletableFuture<Integer> completion() {
        return completion;
    }

    @Override
    public String verifiedProgramSha256() {
        return programSha256;
    }

    @Override
    public boolean supportsDebugWire() {
        return debugWireAvailable;
    }

    @Override
    public boolean supportsDebugWrite() {
        return debugWriteAvailable;
    }

    @Override
    public void onDebugStop(Consumer<RuntimeConnection.DebugStop> listener) {
        debugStop = Objects.requireNonNull(listener);
    }

    @Override
    public CompletableFuture<RuntimeConnection.DebugReply> debugMappings(long start, int count) {
        return debugRequest(e -> StudioDebugWire.mappings(e, start, count));
    }

    @Override
    public CompletableFuture<RuntimeConnection.DebugReply> debugBreakpoints(long start, int count) {
        return debugRequest(e -> StudioDebugWire.breakpoints(e, start, count));
    }

    @Override
    public CompletableFuture<RuntimeConnection.DebugReply> debugBreakpoint(
            long pc, boolean enabled) {
        return debugRequest(e -> StudioDebugWire.breakpoint(e, pc, enabled));
    }

    @Override
    public CompletableFuture<RuntimeConnection.DebugReply> debugFrames(long start, int count) {
        return debugRequest(e -> StudioDebugWire.frames(e, start, count));
    }

    @Override
    public CompletableFuture<RuntimeConnection.DebugReply> debugGlobals(long start, int count) {
        return debugRequest(e -> StudioDebugWire.globals(e, start, count));
    }

    @Override
    public CompletableFuture<RuntimeConnection.DebugReply> debugLocals(
            long frame, long start, int count) {
        return debugRequest(e -> StudioDebugWire.locals(e, frame, start, count));
    }

    @Override
    public CompletableFuture<RuntimeConnection.DebugReply> debugWrite(
            boolean local, long frame, long slot, String type, String value) {
        if (!debugWriteAvailable)
            return CompletableFuture.failedFuture(
                    new UnsupportedOperationException("Runtime debug write unavailable"));
        return debugRequest(e -> StudioDebugWire.write(e, local, frame, slot, type, value));
    }

    @Override
    public CompletableFuture<RuntimeConnection.DebugReply> debugStepFrame() {
        return debugRequest(StudioDebugWire::stepFrame, true);
    }

    @Override
    public CompletableFuture<RuntimeConnection.DebugReply> debugStepSource(
            DebugInspection.Step step) {
        return debugRequest(e -> StudioDebugWire.stepSource(e, step), true);
    }

    private static p.studio.runtime.play.PlayProtocol.DebugResponse.ResultCase expectedResult(
            p.studio.runtime.play.PlayProtocol.DebugRequest request) {
        return switch (request.getOperationCase()) {
            case MAPPINGS -> p.studio.runtime.play.PlayProtocol.DebugResponse.ResultCase.MAPPINGS;
            case BREAKPOINTS ->
                    p.studio.runtime.play.PlayProtocol.DebugResponse.ResultCase.BREAKPOINTS;
            case BREAKPOINT ->
                    p.studio.runtime.play.PlayProtocol.DebugResponse.ResultCase.BREAKPOINT;
            case FRAMES -> p.studio.runtime.play.PlayProtocol.DebugResponse.ResultCase.FRAMES;
            case GLOBALS, LOCALS ->
                    p.studio.runtime.play.PlayProtocol.DebugResponse.ResultCase.VALUES;
            case WRITE -> p.studio.runtime.play.PlayProtocol.DebugResponse.ResultCase.WRITTEN;
            case STEP_FRAME, STEP_SOURCE ->
                    p.studio.runtime.play.PlayProtocol.DebugResponse.ResultCase.ACCEPTED;
            default -> throw new IllegalArgumentException("Missing debug operation");
        };
    }

    private CompletableFuture<RuntimeConnection.DebugReply> debugRequest(
            java.util.function.LongFunction<p.studio.runtime.play.PlayProtocol.DebugRequest>
                    encode) {
        return debugRequest(encode, false);
    }

    private CompletableFuture<RuntimeConnection.DebugReply> debugRequest(
            java.util.function.LongFunction<p.studio.runtime.play.PlayProtocol.DebugRequest> encode,
            boolean step) {
        synchronized (workerAdmission) {
            if (closing.get() || failed.get())
                return CompletableFuture.failedFuture(new IOException("Runtime connection closed"));
            if (!debugWireAvailable)
                return CompletableFuture.failedFuture(
                        new UnsupportedOperationException("Runtime debug protocol unavailable"));
            if (step && state.get() != 2)
                return CompletableFuture.failedFuture(
                        new IllegalStateException("Runtime is not paused"));
            long expected = epoch.get();
            var payload = encode.apply(expected);
            long id = requestSequence.incrementAndGet();
            var future = new CompletableFuture<RuntimeConnection.DebugReply>();
            pendingDebug.put(
                    id,
                    new PendingDebug(
                            expected,
                            System.nanoTime() + TimeUnit.SECONDS.toNanos(5),
                            step,
                            expectedResult(payload),
                            future));
            enqueue(new Packet(Envelope.newBuilder().setRequest(id).setDebugRequest(payload)));
            return future;
        }
    }

    @Override
    public CompletableFuture<Void> startExecution() {
        return command(START);
    }

    @Override
    public CompletableFuture<Void> pause() {
        return command(PAUSE);
    }

    @Override
    public CompletableFuture<Void> resume() {
        return command(RESUME);
    }

    @Override
    public synchronized CompletableFuture<Void> stopAsync() {
        if (completion.isDone())
            return completion.thenApply(code -> {
                if (code != 0)
                    throw new CompletionException(new IOException("Runtime exit " + code));
                return null;
            });
        if (stopResult != null) return stopResult;
        CompletableFuture<Void> accepted = command(STOP);
        stopResult =
                accepted.thenCompose(v -> stopped)
                        .thenCompose(v -> stopOutcome)
                        .thenApply(code -> {
                            if (code != 0)
                                throw new CompletionException(
                                        new IOException("Runtime exit " + code));
                            return (Void) null;
                        })
                        .orTimeout(12, TimeUnit.SECONDS);
        CompletableFuture<Void> result = stopResult;
        stopOutcome.whenComplete((code, error) -> {
            if (error != null) result.completeExceptionally(error);
        });
        result.whenComplete((v, e) -> {
            Throwable why = root(e);
            if (why instanceof RuntimeStopRefusedException) {
                synchronized (this) {
                    if (stopResult == result) stopResult = null;
                }
            } else if (e != null) fail(why);
        });
        return result;
    }

    @Override
    public void close() {
        try {
            stopAsync().join();
        } catch (CompletionException e) {
            if (root(e) instanceof RuntimeException runtime) throw runtime;
            throw e;
        }
    }

    @Override
    public ExecutionFrame acquireLatestFrame() {
        return frames.acquire();
    }

    @Override
    public GameplayTimingSummary gameplayTimingSummary() {
        return frames.timingSummary(System.nanoTime());
    }

    @Override
    public void input(ExecutionInput input) {
        if (state.get() != 1 || debugStepping || closing.get() || failed.get()) return;
        if ((input.buttons() & 4096) != 0
                && (input.touchX() < 0
                        || input.touchY() < 0
                        || input.touchX() >= width
                        || input.touchY() >= height))
            throw new IllegalArgumentException("Touch outside game image");
        enqueue(
                new Packet(
                        Envelope.newBuilder()
                                .setInput(
                                        Input.newBuilder()
                                                .setEpoch(epoch.get())
                                                .setButtons(input.buttons())
                                                .setTouchX(input.touchX())
                                                .setTouchY(input.touchY()))));
    }

    private CompletableFuture<Void> command(int kind) {
        synchronized (workerAdmission) {
            if (closing.get() || failed.get())
                return CompletableFuture.failedFuture(new IOException("Runtime connection closed"));
            long id = requestSequence.incrementAndGet();
            if (kind == STOP) stopRequest = id;
            var future = new CompletableFuture<Void>();
            pending.put(
                    id,
                    new Pending(
                            kind,
                            System.nanoTime() + TimeUnit.SECONDS.toNanos(kind == STOP ? 12 : 5),
                            future));
            var envelope = Envelope.newBuilder().setRequest(id);
            switch (kind) {
                case START -> envelope.setStart(EMPTY);
                case PAUSE -> envelope.setPause(EMPTY);
                case RESUME -> envelope.setResume(EMPTY);
                case STOP -> envelope.setStop(EMPTY);
                default -> throw new IllegalArgumentException("Unknown command");
            }
            enqueue(new Packet(envelope));
            return future;
        }
    }

    private void enqueue(Packet packet) {
        if (!outgoing.offer(packet)) fail(new IOException("Runtime control queue saturated"));
    }

    @Override
    public CompletableFuture<CameraObservation> cameraObservation() {
        if (!cameraObservationAvailable)
            return CompletableFuture.failedFuture(
                    new UnsupportedOperationException("Camera observation unavailable"));
        return cameraPages(0, 0, new ArrayList<>(), 2);
    }

    private CompletableFuture<CameraObservation> cameraPages(
            long revision, int start, ArrayList<CameraObservation.Entry> entries, int retries) {
        CompletableFuture<CameraPage> response;
        long id;
        synchronized (workerAdmission) {
            if (closing.get() || failed.get())
                return CompletableFuture.failedFuture(new IOException("Runtime connection closed"));
            id = requestSequence.incrementAndGet();
            response = new CompletableFuture<>();
            pendingCameras.put(id, response);
            enqueue(
                    new Packet(
                            Envelope.newBuilder()
                                    .setRequest(id)
                                    .setCameraRead(
                                            CameraRead.newBuilder()
                                                    .setRevision(revision)
                                                    .setStart(start))));
        }
        long requestId = id;
        response.orTimeout(3, TimeUnit.SECONDS)
                .whenComplete((unused, failure) -> pendingCameras.remove(requestId, response));
        return response.thenCompose(page -> {
            if (page.getStale()) {
                if (retries == 0)
                    return CompletableFuture.failedFuture(
                            new IOException("Camera list changed during observation"));
                return cameraPages(0, 0, new ArrayList<>(), retries - 1);
            }
            if (page.getRevision() == 0
                    || (revision != 0 && page.getRevision() != revision)
                    || page.getStart() != start
                    || page.getTotal() < 0
                    || page.getTotal() > 4096
                    || page.getEntriesCount() > 8
                    || start + page.getEntriesCount() > page.getTotal()
                    || (page.getEntriesCount() == 0 && start < page.getTotal()))
                return CompletableFuture.failedFuture(
                        new IOException("Invalid camera observation"));
            for (var entry : page.getEntriesList()) {
                if (entry.getPriority() > 100 || entry.getRegistration() == 0)
                    return CompletableFuture.failedFuture(new IOException("Invalid camera entry"));
                entries.add(
                        new CameraObservation.Entry(
                                entry.getSceneName(),
                                entry.getObjectName(),
                                entry.getSceneInstance(),
                                entry.getPriority(),
                                entry.getRegistration(),
                                entry.getSelected()));
            }
            int next = start + page.getEntriesCount();
            if (next < page.getTotal())
                return cameraPages(page.getRevision(), next, entries, retries);
            long selected = entries.stream().filter(CameraObservation.Entry::selected).count();
            if ((!entries.isEmpty() && selected != 1) || (entries.isEmpty() && selected != 0))
                return CompletableFuture.failedFuture(new IOException("Invalid selected camera"));
            return CompletableFuture.completedFuture(
                    new CameraObservation(page.getRevision(), entries));
        });
    }

    private void writeLoop() {
        try {
            while (!closing.get() && !failed.get()) {
                Packet p = outgoing.poll(10, TimeUnit.MILLISECONDS);
                if (p == null) p = logOutgoing.getAndSet(null);
                if (p != null) writer.send(p.envelope());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!closing.get()) fail(e);
        } catch (IOException e) {
            if (!closing.get() && !expectedEnd) fail(e);
        }
    }

    private void controlLoop() {
        try {
            while (!closing.get()) {
                Envelope m = controlReader.receive();
                lastControl = System.nanoTime();
                switch (m.getPayloadCase()) {
                    case RESULT -> result(m);
                    case CAMERA_PAGE -> {
                        var waiting = pendingCameras.remove(m.getRequest());
                        if (waiting != null) waiting.complete(m.getCameraPage());
                    }
                    case DEBUG_RESPONSE -> debugResponse(m);
                    case DEBUG_STOPPED,
                            DEBUG_FRAME_STOPPED,
                            DEBUG_STEP_FAILED,
                            DEBUG_SOURCE_STOPPED -> {
                        var kind = m.getPayloadCase();
                        boolean failedStep = kind == Envelope.PayloadCase.DEBUG_STEP_FAILED;
                        var stop =
                                switch (kind) {
                                    case DEBUG_STOPPED -> m.getDebugStopped();
                                    case DEBUG_FRAME_STOPPED -> m.getDebugFrameStopped();
                                    case DEBUG_STEP_FAILED -> m.getDebugStepFailed();
                                    default -> m.getDebugSourceStopped();
                                };
                        if (m.getRequest() != 0
                                || stop.hasPc() == failedStep
                                || state.get() != 1
                                || (kind != Envelope.PayloadCase.DEBUG_STOPPED && !debugStepping))
                            throw new IOException("Invalid debugger stop notification");
                        long next = stop.getEpoch(), pc = failedStep ? -1 : stop.getPc();
                        if (next == 0
                                || Long.compareUnsigned(next, epoch.get()) <= 0
                                || (!failedStep && pc < 0))
                            throw new IOException("Invalid debugger stop identity");
                        epoch.set(next);
                        state.set(2);
                        debugStepping = false;
                        var reason =
                                failedStep
                                        ? RuntimeConnection.DebugStopReason.STEP_FAILED
                                        : kind == Envelope.PayloadCase.DEBUG_FRAME_STOPPED
                                                ? RuntimeConnection.DebugStopReason.FRAME_COMPLETE
                                                : kind == Envelope.PayloadCase.DEBUG_SOURCE_STOPPED
                                                        ? RuntimeConnection.DebugStopReason
                                                                .SOURCE_COMPLETE
                                                        : RuntimeConnection.DebugStopReason
                                                                .BREAKPOINT;
                        debugStop.accept(new RuntimeConnection.DebugStop(next, pc, reason));
                    }
                    case PONG -> {
                        if (m.getRequest() != 0) throw new IOException("Invalid PONG");
                        var p = m.getPong();
                        long e = p.getEpoch();
                        int s = p.getState();
                        if (e == 0 || s < 0 || s > 2) throw new IOException("Invalid PONG state");
                    }
                    case ERROR -> {
                        if (m.getRequest() != 0)
                            throw new IOException("Unsolicited error has request correlation");
                        var diagnostic = StudioFaults.decodeHost(opaque(m), session, programSha256);
                        fail(new IOException(diagnostic.message()), diagnostic.kind(), diagnostic);
                        terminalControl.complete(null);
                        return;
                    }
                    case FAULT -> {
                        if (m.getRequest() != 0)
                            throw new IOException("Unsolicited fault has request correlation");
                        var diagnostic = StudioFaults.decode(opaque(m), session, programSha256);
                        if (diagnostic.facts().get("finalLogSequence")
                                instanceof String watermark) {
                            terminalDiagnostics =
                                    CompletableFuture.runAsync(
                                            () -> publishTerminalDiagnostic(diagnostic), executor);
                            failure = new IOException(diagnostic.message());
                            state.set(4);
                            sealLogs(watermark.isEmpty() ? null : new BigInteger(watermark));
                        } else {
                            fail(
                                    new IOException(diagnostic.message()),
                                    diagnostic.kind(),
                                    diagnostic);
                            terminalControl.complete(null);
                            return;
                        }
                    }
                    case STOPPED -> {
                        if (m.getRequest() != stopRequest || stopRequest == 0)
                            throw new IOException("Unexpected STOPPED");
                        sealLogs(decodeCursor(m.getStopped()));
                    }
                    case LOG_PAGE -> {
                        synchronized (logMonitor) {
                            if (logFinished) continue;
                            if (logReadRequest == 0
                                    || logReadRequest != m.getRequest()
                                    || logResponseQueued)
                                throw new IOException("Uncorrelated LOG_PAGE");
                            logResponseQueued = true;
                        }
                        executor.execute(() -> receiveLogPage(m));
                    }
                    default -> throw new IOException("Unexpected runtime control message");
                }
            }
        } catch (IOException | RuntimeException e) {
            if (!closing.get() && !(expectedEnd && e instanceof EOFException)) fail(e);
            terminalControl.complete(null);
        }
    }

    private void sealLogs(BigInteger watermark) throws IOException {
        synchronized (logMonitor) {
            if (drainDeadline != 0) throw new IOException("Duplicate execution seal");
            if (logCursor != null && (watermark == null || watermark.compareTo(logCursor) < 0))
                throw new IOException("Final watermark precedes admitted log cursor");
            finalWatermark = watermark;
            long sealedAt = System.nanoTime();
            drainDeadline = sealedAt + LOG_DRAIN_NANOS;
            startTerminalDeadline(sealedAt);
        }
        expectedEnd = true;
        terminalControl.complete(null);
        executor.execute(this::pollLogs);
    }

    private static BigInteger decodeCursor(Cursor cursor) {
        return cursor.hasSequence()
                ? new BigInteger(Long.toUnsignedString(cursor.getSequence()))
                : null;
    }

    private static Cursor cursor(BigInteger value) {
        var result = Cursor.newBuilder();
        if (value != null) result.setSequence(value.longValue());
        return result.build();
    }

    private static byte[] opaque(Envelope m) throws IOException {
        var value =
                switch (m.getPayloadCase()) {
                    case ERROR -> m.getError();
                    case FAULT -> m.getFault();
                    case LOG_PAGE -> m.getLogPage();
                    default -> throw new IOException("Expected opaque payload");
                };
        if (m.hasLogPage() && value.getValue().size() > 16 * 1024)
            throw new IOException("Log page exceeds limit");
        return value.getValue().toByteArray();
    }

    private static LogDrained logDrained(BigInteger value, int outcome) {
        var result = LogDrained.newBuilder().setOutcome(outcome);
        if (value != null) result.setSequence(value.longValue());
        return result.build();
    }

    private void pollLogs() {
        LogHealth finalHealth = null;
        synchronized (logMonitor) {
            if (logFinished || logAdmitting) return;
            boolean disconnected = failed.get();
            if (closing.get() && drainDeadline == 0 && !disconnected) return;
            long now = System.nanoTime();
            boolean drained = sealedHealthRead && Objects.equals(logCursor, finalWatermark);
            if (disconnected || drainDeadline != 0 && (drained || now >= drainDeadline)) {
                var tail =
                        disconnected || !drained
                                ? LogHealth.Tail.UNKNOWN_TAIL
                                : logGap ? LogHealth.Tail.KNOWN_LOSS : LogHealth.Tail.COMPLETE;
                finalHealth = finishLogHealth(tail);
                if (!disconnected) {
                    byte outcome =
                            (byte)
                                    switch (tail) {
                                        case COMPLETE -> 0;
                                        case KNOWN_LOSS -> 1;
                                        default -> 2;
                                    };
                    logOutgoing.set(
                            new Packet(
                                    Envelope.newBuilder()
                                            .setRequest(requestSequence.incrementAndGet())
                                            .setLogDrained(logDrained(logCursor, outcome))));
                }
            } else if (!closing.get()
                    && logReadRequest == 0
                    && logOutgoing.get() == null
                    && now >= nextLogRead) {
                nextLogRead += LOG_POLL_NANOS;
                if (nextLogRead <= now) nextLogRead = now + LOG_POLL_NANOS;
                logReadRequest = requestSequence.incrementAndGet();
                postSealRead = drainDeadline != 0;
                logOutgoing.set(
                        new Packet(
                                Envelope.newBuilder()
                                        .setRequest(logReadRequest)
                                        .setLogRead(cursor(logCursor))));
            }
        }
        if (finalHealth != null) {
            var health = finalHealth;
            Runnable publish =
                    () -> {
                        try {
                            logs.accept(RuntimeLogEntry.health(health));
                            terminalLogPublication.complete(null);
                            if (!failed.get()) stopped.complete(null);
                        } catch (RuntimeException error) {
                            terminalLogPublication.completeExceptionally(error);
                            stopped.completeExceptionally(error);
                        }
                    };
            try {
                executor.execute(publish);
            } catch (RejectedExecutionException closed) {
                publish.run();
            }
        }
    }

    private void receiveLogPage(Envelope message) {
        final BigInteger after;
        synchronized (logMonitor) {
            if (logFinished || logReadRequest != message.getRequest()) return;
            after = logCursor;
        }
        try {
            var page =
                    HeadlessWire.logs(
                            LOG_JSON.readTree(text(opaque(message), 0)),
                            HexFormat.of().formatHex(session),
                            after,
                            32,
                            runtimeLogContext);
            synchronized (logMonitor) {
                if (logFinished || logReadRequest != message.getRequest()) return;
                if (logEpoch != null && !logEpoch.equals(page.logEpoch()))
                    throw new IOException("Runtime log epoch changed");
                if (drainDeadline != 0
                        && page.newestSequence() != null
                        && (finalWatermark == null
                                || page.newestSequence().compareTo(finalWatermark) > 0))
                    throw new IOException("Log page extends beyond the sealed watermark");
                logEpoch = page.logEpoch();
            }
            var entries =
                    page.events().stream()
                            .map(event ->
                                    new RuntimeLogEntry(
                                            ExecutionLogSeverity.valueOf(
                                                    event.level().toUpperCase(Locale.ROOT)),
                                            event.message(),
                                            java.time.Instant.now(),
                                            event.event(),
                                            null))
                            .toList();
            var update = page.health();
            LogHealth health = null;
            boolean deliver = false;
            synchronized (logMonitor) {
                if (logFinished || logReadRequest != message.getRequest()) return;
                if (!failed.get() && (drainDeadline == 0 || System.nanoTime() < drainDeadline)) {
                    health =
                            new LogHealth(
                                    update.filtered(),
                                    update.rejectedPayload(),
                                    update.quota(),
                                    update.eviction(),
                                    update.transport(),
                                    0,
                                    logGap || page.gap(),
                                    update.overflow(),
                                    LogHealth.Tail.OPEN,
                                    finalWatermark,
                                    page.nextAfterSequence());
                    deliver = !entries.isEmpty() || !health.equals(logHealth);
                    // Claim the batch before admission. Final publication must observe its commit
                    // or its failure, but never waits for the sink on the control reader.
                    logAdmitting = true;
                }
            }
            if (health == null) {
                pollLogs();
                return;
            }
            boolean admitted = false;
            BigInteger acknowledgedPrefix = null;
            try {
                if (deliver && logs instanceof RuntimeLogSink sink) {
                    sink.acceptPage(entries, health);
                } else if (deliver) {
                    for (var entry : entries) {
                        logs.accept(entry);
                        acknowledgedPrefix = entry.event().nativeContext().sequence();
                    }
                    logs.accept(RuntimeLogEntry.health(health));
                }
                admitted = true;
            } catch (RuntimeException rejected) {
                // A failed consumer leaves an unknown tail. Its last successful
                // per-row acknowledgement still establishes a lower bound.
                fail(rejected);
            } finally {
                synchronized (logMonitor) {
                    if (admitted || acknowledgedPrefix != null) {
                        logGap = health.gap();
                        logHealth = health;
                        logCursor = admitted ? page.nextAfterSequence() : acknowledgedPrefix;
                    }
                    if (admitted) {
                        // Timing for the current cursor comes from the page that advanced it.
                        sealedHealthRead = postSealRead && System.nanoTime() < drainDeadline;
                        logReadRequest = 0;
                        logResponseQueued = false;
                    }
                    logAdmitting = false;
                }
            }
            pollLogs();
        } catch (IOException | RuntimeException invalid) {
            fail(invalid);
        }
    }

    private LogHealth finishLogHealth(LogHealth.Tail tail) {
        logFinished = true;
        return new LogHealth(
                logHealth.filtered(),
                logHealth.rejectedPayload(),
                logHealth.quota(),
                logHealth.eviction(),
                logHealth.transport(),
                0,
                logGap,
                logHealth.overflow(),
                tail,
                finalWatermark,
                logCursor);
    }

    private void result(Envelope message) throws IOException {
        var result = message.getResult();
        int kind = result.getCommand(), status = result.getStatus();
        long nextEpoch = result.getEpoch(), frame = result.getTick();
        String text = result.getDiagnostic();
        Pending request;
        synchronized (workerAdmission) {
            request = pending.get(message.getRequest());
            if (request == null
                    || request.kind() != kind
                    || status < 0
                    || status > 2
                    || nextEpoch == 0) throw new IOException("Uncorrelated runtime result");
            pending.remove(message.getRequest());
        }
        epoch.set(nextEpoch);
        if (status == 0) {
            switch (kind) {
                case START -> state.compareAndSet(0, 1);
                case RESUME -> state.set(1);
                case PAUSE, STOP -> state.set(2);
                default -> {}
            }
            request.result().complete(null);
            if (kind == PAUSE) publishPauseAcknowledgement(message.getRequest(), nextEpoch, frame);
        } else if (status == 2 && kind == STOP) {
            state.set(2);
            stopRequest = 0;
            request.result().completeExceptionally(new RuntimeStopRefusedException(text));
        } else request.result().completeExceptionally(new IllegalStateException(text));
    }

    private void debugResponse(Envelope message) throws IOException {
        PendingDebug request = pendingDebug.get(message.getRequest());
        if (request == null) throw new IOException("Uncorrelated debug response");
        var response = message.getDebugResponse();
        if (response.getEpoch() == 0) throw new IOException("Invalid debug response epoch");
        if (!pendingDebug.remove(message.getRequest(), request)) return;
        if (response.getEpoch() != request.epoch() || epoch.get() != request.epoch()) {
            request.result()
                    .completeExceptionally(new IllegalStateException("Stale debug response"));
            return;
        }
        if (response.hasError())
            request.result().completeExceptionally(new IllegalStateException(response.getError()));
        else if (response.getResultCase() != request.expected())
            request.result()
                    .completeExceptionally(
                            new IllegalStateException("Unexpected debug response kind"));
        else {
            if (request.step()) {
                debugStepping = true;
                state.set(1);
            }
            try {
                request.result().complete(StudioDebugResponse.decode(response));
            } catch (IOException invalid) {
                request.result().completeExceptionally(invalid);
                throw invalid;
            }
        }
    }

    private void publishPauseAcknowledgement(long request, long epoch, long frame) {
        synchronized (workerAdmission) {
            if (closing.get() || !pauseAcknowledgementPending.compareAndSet(false, true)) return;
            executor.execute(() -> {
                try {
                    logs.accept(
                            RuntimeLogEntry.named(
                                    ExecutionLogSeverity.DEBUG,
                                    "studio.play_control_acknowledged",
                                    "Runtime acknowledged {command} at frame {frame}",
                                    Map.of(
                                            "command",
                                            LogValue.text("pause"),
                                            "request",
                                            unsignedLogValue(request),
                                            "epoch",
                                            unsignedLogValue(epoch),
                                            "frame",
                                            unsignedLogValue(frame))));
                } finally {
                    pauseAcknowledgementPending.set(false);
                }
            });
        }
    }

    private static LogValue unsignedLogValue(long bits) {
        return new LogValue("uint64", new BigInteger(Long.toUnsignedString(bits)));
    }

    private void videoLoop() {
        try {
            while (!closing.get()) {
                byte[] pixels = frames.receive();
                boolean published = false;
                try {
                    Envelope envelope = videoReader.receive(true);
                    if (!envelope.hasFrame() || envelope.getRequest() != 0)
                        throw new IOException("Invalid frame envelope");
                    var frame = envelope.getFrame();
                    if (!frame.getSession().equals(ByteString.copyFrom(session)))
                        throw new IOException("Frame belongs to another session");
                    int bytes = frameBytes(frame.getWidth(), frame.getHeight(), frame.getStride());
                    if (frame.getWidth() != width
                            || frame.getHeight() != height
                            || frame.getFormat() != RGBA8
                            || frame.getEpoch() == 0
                            || frame.getPixels().size() != bytes
                            || frame.hasAudio() && !frame.hasGraphics())
                        throw new IOException("Frame metadata changed or mismatches payload");
                    frame.getPixels().copyTo(pixels, 0);
                    GameplayFrameTiming timing = null;
                    if (frame.hasGraphics()) {
                        var graphics = frame.getGraphics();
                        var audio =
                                frame.hasAudio()
                                        ? new GameplayFrameTiming.Audio(
                                                frame.getAudio().getOverlap(),
                                                frame.getAudio().getWork(),
                                                frame.getAudio().getDuration(),
                                                frame.getAudio().getVoices())
                                        : null;
                        timing =
                                new GameplayFrameTiming(
                                        graphics.getWall(),
                                        graphics.getComposer(),
                                        graphics.getComposition(),
                                        audio);
                    }
                    p.studio.api.execution.GameplaySpriteMetrics sprites = null;
                    if (frame.hasSpriteMetrics()) {
                        var m = frame.getSpriteMetrics();
                        sprites =
                                new p.studio.api.execution.GameplaySpriteMetrics(
                                        m.getSubmitted(),
                                        m.getInvalid(),
                                        m.getCandidateOverflow(),
                                        m.getCulled(),
                                        m.getVisible(),
                                        m.getAdmitted(),
                                        m.getVisibleOverflow());
                    }
                    long frameEpoch = frame.getEpoch(), id = frame.getFrameId();
                    if (Long.compareUnsigned(frameEpoch, epoch.get()) >= 0) {
                        long receivedAt = frames.recordTiming(frameEpoch, timing);
                        LatestFramePool.rgbaToBgraPre(pixels);
                        frames.publishRecorded(pixels, id, frameEpoch, receivedAt, timing, sprites);
                        published = true;
                    }
                    enqueue(
                            new Packet(
                                    Envelope.newBuilder()
                                            .setFrameReceived(
                                                    FrameReceived.newBuilder()
                                                            .setEpoch(frameEpoch)
                                                            .setFrameId(id))));
                } finally {
                    if (!published) frames.recycle(pixels);
                }
            }
        } catch (IOException | RuntimeException e) {
            if (!closing.get() && !expectedEnd) {
                if (stopRequest != 0) {
                    try {
                        stopped.get(2, TimeUnit.SECONDS);
                    } catch (Exception incomplete) {
                        if (!closing.get() && !expectedEnd) fail(e);
                    }
                } else {
                    try {
                        terminalControl.get(2, TimeUnit.SECONDS);
                    } catch (Exception incomplete) {
                        if (!closing.get() && !failed.get()) fail(e);
                    }
                }
            }
        }
    }

    private void heartbeat() {
        if (closing.get() || failed.get()) return;
        long now = System.nanoTime();
        if (now - lastControl > TimeUnit.SECONDS.toNanos(5)) {
            fail(new IOException("Runtime control heartbeat expired"), "watchdog");
            return;
        }
        for (Pending p : pending.values())
            if (now - p.deadline() > 0) {
                fail(new IOException("Runtime command timed out"), "watchdog");
                return;
            }
        for (PendingDebug p : pendingDebug.values())
            if (now - p.deadline() > 0) {
                fail(new IOException("Runtime debug command timed out"), "watchdog");
                return;
            }
        enqueue(new Packet(Envelope.newBuilder().setPing(EMPTY)));
    }

    private void fail(Throwable why) {
        fail(why, "transport");
    }

    private void fail(Throwable why, String kind) {
        fail(why, kind, null);
    }

    private void fail(Throwable why, String kind, RuntimeDiagnostic terminal) {
        synchronized (workerAdmission) {
            if (closing.get() || !failed.compareAndSet(false, true)) return;
            failure = why;
            state.set(4);
            startTerminalDeadline(System.nanoTime());
            var reason =
                    Objects.requireNonNullElse(why.getMessage(), why.getClass().getSimpleName());
            var diagnostic =
                    terminal == null
                            ? RuntimeDiagnostic.failure(
                                    HexFormat.of().formatHex(session), kind, reason)
                            : terminal;
            var priorDiagnostic = terminalDiagnostics;
            terminalDiagnostics =
                    CompletableFuture.runAsync(
                            () -> {
                                priorDiagnostic.handle((ignored, priorFailure) -> null).join();
                                publishTerminalDiagnostic(diagnostic);
                                logs.accept(
                                        RuntimeLogEntry.named(
                                                ExecutionLogSeverity.ERROR,
                                                "runtime.connection_failed",
                                                "Runtime connection failed: {reason}",
                                                Map.of(
                                                        "reason",
                                                        LogValue.text(reason),
                                                        "kind",
                                                        LogValue.text(kind))));
                            },
                            executor);
            var abandoned = List.copyOf(pending.values());
            pending.clear();
            var abandonedDebug = List.copyOf(pendingDebug.values());
            pendingDebug.clear();
            var abandonedCameras = List.copyOf(pendingCameras.values());
            pendingCameras.clear();
            executor.execute(() -> {
                stopped.completeExceptionally(why);
                for (Pending command : abandoned) command.result().completeExceptionally(why);
                for (PendingDebug command : abandonedDebug)
                    command.result().completeExceptionally(why);
                for (var camera : abandonedCameras) camera.completeExceptionally(why);
            });
            closeSockets();
            frames.close();
            timer.shutdownNow();
            // The connection owns this process handle and its termination observation.
            executor.execute(() -> verifyTermination(why));
            executor.execute(this::pollLogs);
        }
    }

    private void verifyTermination(Throwable why) {
        StudioRuntimeGateway.destroyOwnedProcess(process);
        long deadline = terminalObservationDeadline.get();
        while (true) {
            try {
                if (!process.waitFor(remainingNanos(deadline), TimeUnit.NANOSECONDS)) {
                    var unconfirmed = new IOException("Runtime termination is not confirmed", why);
                    failure = unconfirmed;
                    logs.accept(
                            RuntimeLogEntry.named(
                                    ExecutionLogSeverity.ERROR,
                                    "runtime.termination_unconfirmed",
                                    unconfirmed.getMessage(),
                                    Map.of()));
                }
                return;
            } catch (InterruptedException stopped) {
                /* Observe against the same deadline. */
            }
        }
    }

    private void publishTerminalDiagnostic(RuntimeDiagnostic diagnostic) {
        diagnostics.accept(diagnostic);
        logs.accept(
                RuntimeLogEntry.named(
                        ExecutionLogSeverity.ERROR,
                        "runtime.diagnostic",
                        "{summary}",
                        Map.of(
                                "kind",
                                LogValue.text(diagnostic.kind()),
                                "summary",
                                LogValue.text(diagnostic.message()))));
    }

    private void startTerminalDeadline(long observedAt) {
        terminalObservationDeadline.compareAndSet(0, observedAt + TimeUnit.SECONDS.toNanos(2));
    }

    private long remainingNanos(long processDeadline) {
        long observationDeadline = terminalObservationDeadline.get();
        long deadline =
                observationDeadline == 0
                        ? processDeadline
                        : Math.min(processDeadline, observationDeadline);
        return Math.max(0, deadline - System.nanoTime());
    }

    private void closeSockets() {
        StudioRuntimeGateway.close(control);
        StudioRuntimeGateway.close(video);
    }

    private static Throwable root(Throwable failure) {
        while ((failure instanceof CompletionException || failure instanceof ExecutionException)
                && failure.getCause() != null) failure = failure.getCause();
        return failure;
    }
}
