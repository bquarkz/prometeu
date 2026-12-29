package p.studio.app.runtime.studio;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.runtime.studio.StudioWire.*;

import com.google.protobuf.ByteString;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import p.studio.api.execution.LogHealth;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.core.runtime.RuntimeConnection;
import p.studio.core.runtime.RuntimeConnection.Breakpoint;
import p.studio.core.runtime.RuntimeConnection.DebugStop;
import p.studio.core.runtime.RuntimeLogSink;
import p.studio.runtime.play.PlayProtocol;
import p.studio.runtime.play.PlayProtocol.*;

class StudioRuntimeLogDrainTest {
    private static final Envelope.PayloadCase START = Envelope.PayloadCase.START,
            PAUSE = Envelope.PayloadCase.PAUSE,
            RESUME = Envelope.PayloadCase.RESUME,
            STOP = Envelope.PayloadCase.STOP,
            LOG_READ = Envelope.PayloadCase.LOG_READ,
            LOG_DRAINED = Envelope.PayloadCase.LOG_DRAINED,
            DEBUG_REQUEST = Envelope.PayloadCase.DEBUG_REQUEST;

    @Test
    void cameraObservationCollectsConsistentPages() throws Exception {
        try (var peer = new Peer(entry -> {}, "fixture", true)) {
            var observed = peer.connection.cameraObservation();
            var first = peer.nextDebugControl(Envelope.PayloadCase.CAMERA_READ);
            assertEquals(0, first.getCameraRead().getRevision());
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(first.getRequest())
                            .setCameraPage(
                                    CameraPage.newBuilder()
                                            .setRevision(7)
                                            .setTotal(2)
                                            .addEntries(
                                                    CameraEntry.newBuilder()
                                                            .setSceneName("Room")
                                                            .setObjectName("Follow")
                                                            .setPriority(20)
                                                            .setRegistration(2)
                                                            .setSelected(true))));
            var second = peer.nextDebugControl(Envelope.PayloadCase.CAMERA_READ);
            assertEquals(7, second.getCameraRead().getRevision());
            assertEquals(1, second.getCameraRead().getStart());
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(second.getRequest())
                            .setCameraPage(
                                    CameraPage.newBuilder()
                                            .setRevision(7)
                                            .setStart(1)
                                            .setTotal(2)
                                            .addEntries(
                                                    CameraEntry.newBuilder()
                                                            .setSceneName("Menu")
                                                            .setObjectName("Camera")
                                                            .setRegistration(1))));
            var snapshot = observed.get(2, TimeUnit.SECONDS);
            assertEquals(2, snapshot.cameras().size());
            assertEquals("Follow", snapshot.cameras().getFirst().object());
            assertTrue(snapshot.cameras().getFirst().selected());
            assertEquals("Menu", snapshot.cameras().get(1).scene());
        }
    }

    @Test
    void cameraObservationRestartsIfQueueChangesBetweenPages() throws Exception {
        try (var peer = new Peer(entry -> {}, "fixture", true)) {
            var observed = peer.connection.cameraObservation();
            var first = peer.nextDebugControl(Envelope.PayloadCase.CAMERA_READ);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(first.getRequest())
                            .setCameraPage(
                                    CameraPage.newBuilder()
                                            .setRevision(7)
                                            .setTotal(2)
                                            .addEntries(
                                                    CameraEntry.newBuilder()
                                                            .setRegistration(1)
                                                            .setSelected(true))));
            var second = peer.nextDebugControl(Envelope.PayloadCase.CAMERA_READ);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(second.getRequest())
                            .setCameraPage(
                                    CameraPage.newBuilder()
                                            .setRevision(8)
                                            .setStart(1)
                                            .setStale(true)));
            var restart = peer.nextDebugControl(Envelope.PayloadCase.CAMERA_READ);
            assertEquals(0, restart.getCameraRead().getRevision());
            assertEquals(0, restart.getCameraRead().getStart());
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(restart.getRequest())
                            .setCameraPage(CameraPage.newBuilder().setRevision(8)));
            assertTrue(observed.get(2, TimeUnit.SECONDS).cameras().isEmpty());
        }
    }

    @Test
    void malformedCorrelatedResultFailsThePendingCommand() throws Exception {
        try (var peer = new Peer(entry -> {})) {
            var start = peer.connection.startExecution();
            var request = peer.nextDebugControl(START);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(request.getRequest())
                            .setResult(Result.newBuilder().setCommand(4).setEpoch(1)));
            assertThrows(ExecutionException.class, () -> start.get(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void breakpointStopCarriesTheNewEpochAndInstructionAddress() throws Exception {
        try (var peer = new Peer(entry -> {}, "fixture+studio-debug-typed-v1")) {
            var observed = new CompletableFuture<DebugStop>();
            peer.connection.onDebugStop(observed::complete);
            var start = peer.connection.startExecution();
            var request = peer.nextDebugControl(START);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(request.getRequest())
                            .setResult(Result.newBuilder().setCommand(3).setEpoch(1)));
            start.get(2, TimeUnit.SECONDS);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setDebugStopped(
                                    PlayProtocol.DebugStop.newBuilder().setEpoch(2).setPc(42)));
            assertEquals(new DebugStop(2, 42), observed.get(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void debugBreakpointAcknowledgementIsReturnedToItsRequester() throws Exception {
        try (var peer = new Peer(entry -> {}, "fixture+studio-debug-typed-v1")) {
            var install = peer.connection.debugBreakpoint(42, true);
            var request = peer.nextDebugControl(DEBUG_REQUEST);
            assertEquals(StudioDebugWire.breakpoint(1, 42, true), request.getDebugRequest());

            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(request.getRequest())
                            .setDebugResponse(
                                    DebugResponse.newBuilder()
                                            .setEpoch(1)
                                            .setBreakpoint(
                                                    DebugBreakpointRequest.newBuilder()
                                                            .setPc(42)
                                                            .setEnabled(true))));
            assertEquals(new Breakpoint(42, true), install.get(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void debugRepliesAreCorrelatedAndInvalidatedByANewerPauseEpoch() throws Exception {
        try (var peer = new Peer(entry -> {}, "fixture+studio-debug-typed-v1")) {
            var read = peer.connection.debugFrames(0, 1);
            var request = peer.nextDebugControl(DEBUG_REQUEST);
            assertEquals(StudioDebugWire.frames(1, 0, 1), request.getDebugRequest());
            var pause = peer.connection.pause();
            var pauseRequest = peer.nextDebugControl(PAUSE);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(pauseRequest.getRequest())
                            .setResult(Result.newBuilder().setCommand(4).setEpoch(2)));
            pause.get(2, TimeUnit.SECONDS);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(request.getRequest())
                            .setDebugResponse(
                                    DebugResponse.newBuilder()
                                            .setEpoch(1)
                                            .setFrames(DebugFrames.newBuilder())));
            assertThrows(ExecutionException.class, () -> read.get(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void stepFailurePublishesStopWithoutPc() throws Exception {
        try (var peer = new Peer(entry -> {}, "fixture+studio-debug-typed-v1")) {
            var pause = peer.connection.pause();
            var pauseRequest = peer.nextDebugControl(PAUSE);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(pauseRequest.getRequest())
                            .setResult(Result.newBuilder().setCommand(4).setEpoch(2)));
            pause.get(2, TimeUnit.SECONDS);
            var observed = new CompletableFuture<DebugStop>();
            peer.connection.onDebugStop(observed::complete);
            var step = peer.connection.debugStepFrame();
            var stepRequest = peer.nextDebugControl(DEBUG_REQUEST);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(stepRequest.getRequest())
                            .setDebugResponse(
                                    DebugResponse.newBuilder()
                                            .setEpoch(2)
                                            .setAccepted(Empty.getDefaultInstance())));
            step.get(2, TimeUnit.SECONDS);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setDebugStepFailed(PlayProtocol.DebugStop.newBuilder().setEpoch(3)));
            assertEquals(
                    new DebugStop(3, -1, RuntimeConnection.DebugStopReason.STEP_FAILED),
                    observed.get(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void rejectsCorrelatedResponseOfWrongKind() throws Exception {
        try (var peer = new Peer(entry -> {}, "fixture+studio-debug-typed-v1")) {
            var read = peer.connection.debugFrames(0, 1);
            var request = peer.nextDebugControl(DEBUG_REQUEST);
            peer.writer.send(
                    Envelope.newBuilder()
                            .setRequest(request.getRequest())
                            .setDebugResponse(
                                    DebugResponse.newBuilder()
                                            .setEpoch(1)
                                            .setValues(DebugValues.newBuilder())));
            assertThrows(ExecutionException.class, () -> read.get(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void oldPlayHostRejectsDebugLocallyWithoutSendingAnUnknownMessage() throws Exception {
        try (var peer = new Peer(entry -> {})) {
            var failure =
                    assertThrows(
                            ExecutionException.class,
                            () -> peer.connection.debugFrames(0, 1).get(2, TimeUnit.SECONDS));
            assertInstanceOf(UnsupportedOperationException.class, failure.getCause());
        }
    }

    @Test
    void cursorEqualityRequiresAnObservedSealedHealthSnapshot() throws Exception {
        var terminal = new CompletableFuture<LogHealth>();
        try (var peer = new Peer(sink(terminal))) {
            var pendingRead = peer.next(LOG_READ);
            var stop = peer.connection.stopAsync();
            peer.seal(peer.next(STOP), 0);
            // This reply represents a read captured before STOPPED. Its cursor
            // catches up, but newer unsequenced rejections must still be read.
            peer.page(pendingRead, true, 0);
            var sealedRead = peer.next(LOG_READ);
            assertCursor(sealedRead, 0, -1);
            peer.page(sealedRead, false, 7);
            assertCursor(peer.next(LOG_DRAINED), 0, 0);
            peer.process.exit(0);
            stop.get(2, TimeUnit.SECONDS);
            var health = terminal.get(1, TimeUnit.SECONDS);
            assertEquals(LogHealth.Tail.COMPLETE, health.tail());
            assertEquals(BigInteger.ZERO, health.admittedCursor());
            assertEquals(BigInteger.valueOf(7), health.rejectedPayload());
        }
    }

    @Test
    void overdueDrainOrdersFinalHealthAfterTheInProgressBatchCommit() throws Exception {
        var admitted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var terminal = new CompletableFuture<LogHealth>();
        try (var peer = new Peer(stallingSink(admitted, release, terminal))) {
            try {
                peer.page(peer.next(LOG_READ), true, 0);
                assertTrue(admitted.await(2, TimeUnit.SECONDS));
                var pause = peer.connection.pause();
                var pauseRequest = peer.nextDebugControl(PAUSE);
                peer.writer.send(
                        Envelope.newBuilder()
                                .setRequest(pauseRequest.getRequest())
                                .setResult(Result.newBuilder().setCommand(4).setEpoch(1)));
                pause.get(2, TimeUnit.SECONDS);
                var resume = peer.connection.resume();
                var resumeRequest = peer.nextDebugControl(RESUME);
                peer.writer.send(
                        Envelope.newBuilder()
                                .setRequest(resumeRequest.getRequest())
                                .setResult(Result.newBuilder().setCommand(5).setEpoch(1)));
                resume.get(2, TimeUnit.SECONDS);
                var stop = peer.connection.stopAsync();
                peer.seal(peer.next(STOP), 1);
                // The callback has accepted a record but has not returned the
                // batch acknowledgement. An old cursor may not be published.
                peer.control.setSoTimeout(650);
                assertThrows(SocketTimeoutException.class, () -> peer.next(LOG_DRAINED));
                assertFalse(terminal.isDone());
                release.countDown();
                peer.control.setSoTimeout(2000);
                assertCursor(peer.next(LOG_DRAINED), 0, 2);
                peer.process.exit(0);
                stop.get(2, TimeUnit.SECONDS);
                var health = terminal.get(1, TimeUnit.SECONDS);
                assertEquals(LogHealth.Tail.UNKNOWN_TAIL, health.tail());
                assertEquals(BigInteger.ZERO, health.admittedCursor());
                assertEquals(BigInteger.ONE, health.finalWatermark());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void aTimelySealedPageDoesNotAttestTheFinalPageAcknowledgedAfterExpiry() throws Exception {
        var admitted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var terminal = new CompletableFuture<LogHealth>();
        var report = sink(terminal);
        RuntimeLogSink sink =
                entry -> {
                    boolean finalPage =
                            entry.entries().stream()
                                    .anyMatch(row ->
                                            BigInteger.TWO.equals(
                                                    row.event().nativeContext().sequence()));
                    if (finalPage) {
                        admitted.countDown();
                        try {
                            assertTrue(release.await(3, TimeUnit.SECONDS));
                        } catch (InterruptedException stopped) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(stopped);
                        }
                    }
                    report.accept(entry);
                };
        try (var peer = new Peer(sink)) {
            try {
                var inFlight = peer.next(LOG_READ);
                var stop = peer.connection.stopAsync();
                peer.seal(peer.next(STOP), 2);
                peer.page(inFlight, 0, 1, 0, 0);
                var firstSealedRead = peer.next(LOG_READ);
                assertCursor(firstSealedRead, 0, -1);
                peer.page(firstSealedRead, 1, 1, 2, 1);
                var lastSealedRead = peer.next(LOG_READ);
                assertCursor(lastSealedRead, 1, -1);
                peer.page(lastSealedRead, 2, 1, 2, 5);
                assertTrue(admitted.await(2, TimeUnit.SECONDS));
                peer.control.setSoTimeout(550);
                assertThrows(SocketTimeoutException.class, () -> peer.next(LOG_DRAINED));
                assertFalse(terminal.isDone());
                release.countDown();
                peer.control.setSoTimeout(2000);
                assertCursor(peer.next(LOG_DRAINED), 2, 2);
                peer.process.exit(0);
                stop.get(2, TimeUnit.SECONDS);
                var health = terminal.get(1, TimeUnit.SECONDS);
                assertEquals(LogHealth.Tail.UNKNOWN_TAIL, health.tail());
                assertEquals(BigInteger.TWO, health.admittedCursor());
                assertEquals(BigInteger.valueOf(5), health.rejectedPayload());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void stopFailureKeepsCompletionPendingUntilBothPipeWorkersReturn() throws Exception {
        for (boolean stdoutFirst : new boolean[] {true, false}) {
            var stdout = new CountDownLatch(1);
            var stderr = new CountDownLatch(1);
            var started = new CountDownLatch(2);
            var terminal = new CompletableFuture<LogHealth>();
            try (var peer = new Peer(sink(terminal))) {
                StudioRuntimeGateway.drain(
                        gatedPipe(started, stdout), false, ignored -> {}, peer.io);
                StudioRuntimeGateway.drain(
                        gatedPipe(started, stderr), true, ignored -> {}, peer.io);
                try {
                    assertTrue(started.await(1, TimeUnit.SECONDS));
                    var inFlight = peer.next(LOG_READ);
                    var stop = peer.connection.stopAsync();
                    peer.seal(peer.next(STOP), 0);
                    peer.page(inFlight, true, 0);
                    peer.page(peer.next(LOG_READ), false, 0);
                    assertCursor(peer.next(LOG_DRAINED), 0, 0);
                    peer.process.exit(0);
                    var failure =
                            assertThrows(
                                    ExecutionException.class,
                                    () -> stop.get(2250, TimeUnit.MILLISECONDS));
                    assertEquals(
                            "Runtime worker cleanup is not confirmed",
                            failure.getCause().getMessage());
                    assertEquals(LogHealth.Tail.COMPLETE, terminal.get(1, TimeUnit.SECONDS).tail());
                    assertFalse(peer.connection.completion().isDone());
                    (stdoutFirst ? stdout : stderr).countDown();
                    assertThrows(
                            TimeoutException.class,
                            () -> peer.connection.completion().get(50, TimeUnit.MILLISECONDS));
                    (stdoutFirst ? stderr : stdout).countDown();
                    assertThrows(
                            ExecutionException.class,
                            () -> peer.connection.completion().get(1, TimeUnit.SECONDS));
                } finally {
                    stdout.countDown();
                    stderr.countDown();
                }
            }
        }
    }

    private static InputStream gatedPipe(CountDownLatch started, CountDownLatch release) {
        return new InputStream() {
            @Override
            public int read() {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
                return -1;
            }
        };
    }

    @Test
    void disconnectKeepsTheCursorOfTheBatchCompletingAdmission() throws Exception {
        var admitted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var terminal = new CompletableFuture<LogHealth>();
        try (var peer = new Peer(stallingSink(admitted, release, terminal))) {
            try {
                peer.page(peer.next(LOG_READ), true, 0);
                assertTrue(admitted.await(2, TimeUnit.SECONDS));
                peer.control.close();
                assertTrue(peer.process.exited.await(2, TimeUnit.SECONDS));
                assertFalse(terminal.isDone());
                release.countDown();
                var health = terminal.get(1, TimeUnit.SECONDS);
                assertEquals(LogHealth.Tail.UNKNOWN_TAIL, health.tail());
                assertEquals(BigInteger.ZERO, health.admittedCursor());
                assertThrows(
                        ExecutionException.class,
                        () -> peer.connection.completion().get(2, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void perRowConsumerFailureKeepsTheLastAcknowledgedPrefixAndAnUnknownTail() throws Exception {
        var terminal = new CompletableFuture<LogHealth>();
        var downstream = sink(terminal);
        try (var peer =
                new Peer(entry -> {
                    if (entry.event() != null
                            && entry.event().nativeContext() != null
                            && BigInteger.ONE.equals(entry.event().nativeContext().sequence()))
                        throw new IllegalStateException("Fixture consumer rejected second event");
                    downstream.accept(entry);
                })) {
            peer.page(peer.next(LOG_READ), 2, 0);
            var health = terminal.get(2, TimeUnit.SECONDS);
            assertEquals(LogHealth.Tail.UNKNOWN_TAIL, health.tail());
            assertEquals(BigInteger.ZERO, health.admittedCursor());
            assertThrows(
                    ExecutionException.class,
                    () -> peer.connection.completion().get(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void terminationTimeoutReportsUnknownExitAndKeepsProcessCompletionPending() throws Exception {
        var reported = new CompletableFuture<RuntimeLogEntry>();
        try (var peer =
                new Peer(entry -> {
                    if (entry.event() != null
                            && entry.event().name().equals("runtime.termination_unconfirmed"))
                        reported.complete(entry);
                })) {
            peer.process.ignoreDestroy = true;
            peer.process.observer.get(1, TimeUnit.SECONDS).interrupt();
            peer.control.close();
            assertEquals(
                    "Runtime termination is not confirmed",
                    reported.get(2250, TimeUnit.MILLISECONDS).message());
            assertThrows(
                    ExecutionException.class,
                    () -> peer.connection.stopAsync().get(1, TimeUnit.SECONDS));
            assertTrue(peer.process.isAlive());
            assertFalse(peer.connection.completion().isDone());
            peer.process.exit(1);
            var failure =
                    assertThrows(
                            ExecutionException.class,
                            () -> peer.connection.completion().get(1, TimeUnit.SECONDS));
            assertEquals("Runtime termination is not confirmed", failure.getCause().getMessage());
        }
    }

    @Test
    void queuedExitPublicationSettlesAbandonedCommandsAfterTheDeadline() throws Exception {
        var terminal = new CompletableFuture<LogHealth>();
        try (var peer = new Peer(sink(terminal))) {
            var inFlight = peer.next(LOG_READ);
            var abandoned = peer.connection.pause();
            peer.next(PAUSE);
            var stop = peer.connection.stopAsync();
            peer.seal(peer.next(STOP), 0);
            peer.page(inFlight, true, 0);
            peer.page(peer.next(LOG_READ), false, 0);
            assertCursor(peer.next(LOG_DRAINED), 0, 0);
            terminal.get(1, TimeUnit.SECONDS);
            var queued = new CompletableFuture<Runnable>();
            peer.holdNext.set(queued);
            peer.process.exit(0);
            var publish = queued.get(1, TimeUnit.SECONDS);
            assertThrows(ExecutionException.class, () -> stop.get(2250, TimeUnit.MILLISECONDS));
            assertFalse(peer.connection.completion().isDone());
            publish.run();
            var failure =
                    assertThrows(
                            ExecutionException.class,
                            () -> abandoned.get(500, TimeUnit.MILLISECONDS));
            assertEquals("Runtime exited", failure.getCause().getMessage());
        }
    }

    private static RuntimeLogSink sink(CompletableFuture<LogHealth> terminal) {
        return entry -> {
            if (entry.health() != null && entry.health().tail() != LogHealth.Tail.OPEN)
                terminal.complete(entry.health());
        };
    }

    private static RuntimeLogSink stallingSink(
            CountDownLatch admitted,
            CountDownLatch release,
            CompletableFuture<LogHealth> terminal) {
        var downstream = sink(terminal);
        return entry -> {
            if (!entry.entries().isEmpty()) {
                assertEquals("test.one", entry.entries().getFirst().event().name());
                admitted.countDown();
                try {
                    assertTrue(release.await(3, TimeUnit.SECONDS));
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(stopped);
                }
            }
            downstream.accept(entry);
        };
    }

    private static void assertCursor(Envelope message, long cursor, int outcome) {
        if (outcome == -1) {
            assertTrue(message.getLogRead().hasSequence());
            assertEquals(cursor, message.getLogRead().getSequence());
        } else {
            assertTrue(message.getLogDrained().hasSequence());
            assertEquals(cursor, message.getLogDrained().getSequence());
            assertEquals(outcome, message.getLogDrained().getOutcome());
        }
    }

    private static final class Peer implements AutoCloseable {
        private final TestProcess process = new TestProcess();
        private final java.util.concurrent.atomic.AtomicReference<CompletableFuture<Runnable>>
                holdNext = new java.util.concurrent.atomic.AtomicReference<>();
        private final ExecutorService io =
                Executors.newThreadPerTaskExecutor(task ->
                        Thread.ofVirtual()
                                .unstarted(() -> {
                                    var held = holdNext.getAndSet(null);
                                    if (held != null) {
                                        var release = new CountDownLatch(1);
                                        held.complete(release::countDown);
                                        try {
                                            release.await();
                                        } catch (InterruptedException stopped) {
                                            Thread.currentThread().interrupt();
                                        }
                                    }
                                    task.run();
                                }));
        private final Socket control, video, clientControl, clientVideo;
        private final Reader reader;
        private final Writer writer;
        private final StudioRuntimeConnection connection;

        Peer(java.util.function.Consumer<RuntimeLogEntry> sink) throws Exception {
            this(sink, "fixture");
        }

        Peer(java.util.function.Consumer<RuntimeLogEntry> sink, String version) throws Exception {
            this(sink, version, false);
        }

        Peer(java.util.function.Consumer<RuntimeLogEntry> sink, String version, boolean cameras)
                throws Exception {
            try (var listener = new ServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
                clientControl =
                        new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
                control = listener.accept();
                clientVideo = new Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort());
                video = listener.accept();
            }
            control.setSoTimeout(2000);
            reader = new Reader(control.getInputStream());
            writer = new Writer(control.getOutputStream());
            connection =
                    new StudioRuntimeConnection(
                            process,
                            clientControl,
                            clientVideo,
                            new Reader(clientControl.getInputStream()),
                            new Reader(clientVideo.getInputStream()),
                            new byte[16],
                            1,
                            1,
                            "ab".repeat(32),
                            version,
                            cameras,
                            diagnostic -> {},
                            sink,
                            io);
        }

        Envelope nextDebugControl(Envelope.PayloadCase expected) throws Exception {
            for (; ; ) {
                var message = reader.receive();
                if (message.getPayloadCase() == LOG_READ) {
                    String cursor =
                            message.getLogRead().hasSequence()
                                    ? Long.toUnsignedString(message.getLogRead().getSequence())
                                    : "null";
                    String empty =
                            "{\"sessionId\":\"00000000000000000000000000000000\",\"logEpoch\":0,\"events\":[],\"oldestSequence\":null,\"newestSequence\":null,\"nextAfterSequence\":"
                                    + cursor
                                    + ",\"gap\":false,\"overflow\":false,\"health\":{\"filtered\":0,\"rejectedPayload\":0,\"quota\":0,\"eviction\":0,\"transport\":0}}";
                    writer.send(
                            Envelope.newBuilder()
                                    .setRequest(message.getRequest())
                                    .setLogPage(
                                            Bytes.newBuilder()
                                                    .setValue(ByteString.copyFromUtf8(empty))));
                    continue;
                }
                if (message.getPayloadCase() == Envelope.PayloadCase.PING) {
                    writer.send(
                            Envelope.newBuilder()
                                    .setPong(Pong.newBuilder().setEpoch(1).setState(2)));
                    continue;
                }
                assertEquals(expected, message.getPayloadCase());
                return message;
            }
        }

        Envelope next(Envelope.PayloadCase expected) throws Exception {
            for (; ; ) {
                var message = reader.receive();
                if (message.getPayloadCase() == Envelope.PayloadCase.PING) {
                    writer.send(
                            Envelope.newBuilder()
                                    .setPong(Pong.newBuilder().setEpoch(1).setState(2)));
                    continue;
                }
                assertEquals(expected, message.getPayloadCase());
                return message;
            }
        }

        void seal(Envelope stop, long watermark) throws Exception {
            long request = stop.getRequest();
            writer.send(
                    Envelope.newBuilder()
                            .setRequest(request)
                            .setResult(Result.newBuilder().setCommand(6).setEpoch(1)));
            writer.send(
                    Envelope.newBuilder()
                            .setRequest(request)
                            .setStopped(Cursor.newBuilder().setSequence(watermark)));
        }

        void page(Envelope request, boolean record, long rejected) throws Exception {
            page(request, record ? 1 : 0, rejected);
        }

        void page(Envelope request, int count, long rejected) throws Exception {
            page(request, 0, count, Math.max(0, count - 1), rejected);
        }

        void page(Envelope request, int first, int count, int newest, long rejected)
                throws Exception {
            String event =
                    """
                    {"sequence":%d,"timestampMs":0,"frame":0,"level":"info","source":"vm","appId":null,"tag":0,
                    "name":"test.one","category":"test","template":"event","properties":{},"message":"event"}
                    """;
            var events = new java.util.StringJoiner(",", "[", "]");
            for (int i = 0; i < count; i++) events.add(event.formatted(first + i));
            int cursor = Math.max(0, first + count - 1);
            String page =
                    """
                    {"sessionId":"00000000000000000000000000000000","logEpoch":0,"events":%s,
                    "oldestSequence":0,"newestSequence":%d,"nextAfterSequence":%d,"gap":false,"overflow":false,
                    "health":{"filtered":0,"rejectedPayload":%d,"quota":0,"eviction":0,"transport":0}}
                    """
                            .formatted(events, newest, cursor, rejected);
            writer.send(
                    Envelope.newBuilder()
                            .setRequest(request.getRequest())
                            .setLogPage(
                                    Bytes.newBuilder().setValue(ByteString.copyFromUtf8(page))));
        }

        @Override
        public void close() {
            process.exit(1);
            StudioRuntimeGateway.close(control);
            StudioRuntimeGateway.close(video);
            StudioRuntimeGateway.close(clientControl);
            StudioRuntimeGateway.close(clientVideo);
            try {
                connection.completion().get(3, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException ignored) {
            }
            io.shutdownNow();
        }
    }

    private static final class TestProcess extends Process {
        private final CountDownLatch exited = new CountDownLatch(1);
        private final CompletableFuture<Thread> observer = new CompletableFuture<>();
        private volatile int code;
        private volatile boolean ignoreDestroy;

        synchronized void exit(int status) {
            if (exited.getCount() == 0) return;
            code = status;
            exited.countDown();
        }

        @Override
        public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public int waitFor() throws InterruptedException {
            observer.complete(Thread.currentThread());
            exited.await();
            return code;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit timeUnit) throws InterruptedException {
            return exited.await(timeout, timeUnit);
        }

        @Override
        public int exitValue() {
            if (exited.getCount() != 0) throw new IllegalThreadStateException();
            return code;
        }

        @Override
        public void destroy() {
            if (!ignoreDestroy) exit(1);
        }
    }
}
