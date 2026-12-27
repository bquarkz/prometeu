package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import p.studio.api.automation.ControlDeniedException;
import p.studio.api.execution.*;
import p.studio.api.operation.*;
import p.studio.api.project.*;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.api.shipper.*;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.runtime.*;
import p.studio.core.session.DefaultAutomationSession;
import p.studio.core.support.ControlledOperations;

class InteractiveExecutionControllerTest {
    @TempDir Path root;

    static final class Connection implements RuntimeConnection {
        final CompletableFuture<Integer> exit = new CompletableFuture<>();
        final List<String> commands = new CopyOnWriteArrayList<>();
        boolean refuse;
        java.util.function.Consumer<RuntimeConnection.DebugStop> debugStop = ignored -> {};
        boolean stopOnStart, stopOnResume;
        boolean debugSupported;
        boolean writeSupported;
        CompletableFuture<RuntimeConnection.DebugReply> writeReply;
        String programDigest = "";
        CompletableFuture<RuntimeConnection.DebugReply> globalsReply;
        volatile RuntimeConnection.DebugReply framesReply;
        final java.util.SortedSet<Long> installed = new java.util.TreeSet<>();

        public boolean supportsDebugWire() {
            return debugSupported;
        }

        public boolean supportsDebugWrite() {
            return writeSupported;
        }

        public String verifiedProgramSha256() {
            return programDigest;
        }

        public CompletableFuture<RuntimeConnection.DebugReply> debugMappings(
                long start, int count) {
            commands.add("mappings");
            return CompletableFuture.completedFuture(
                    new RuntimeConnection.Mappings(
                            0,
                            16,
                            List.of(
                                    new RuntimeConnection.Mapping(
                                            2, new RuntimeConnection.Span(3, 0, 3)))));
        }

        public CompletableFuture<RuntimeConnection.DebugReply> debugBreakpoint(
                long pc, boolean enabled) {
            commands.add("breakpoint");
            if (enabled) installed.add(pc);
            else installed.remove(pc);
            return CompletableFuture.completedFuture(new RuntimeConnection.Breakpoint(pc, enabled));
        }

        public CompletableFuture<RuntimeConnection.DebugReply> debugBreakpoints(
                long start, int count) {
            var values = installed.stream().skip(start).limit(count).toList();
            return CompletableFuture.completedFuture(
                    new RuntimeConnection.Breakpoints(start, 16, installed.size(), values));
        }

        public CompletableFuture<RuntimeConnection.DebugReply> debugGlobals(long start, int count) {
            return globalsReply;
        }

        public CompletableFuture<RuntimeConnection.DebugReply> debugFrames(long start, int count) {
            return CompletableFuture.completedFuture(framesReply);
        }

        public CompletableFuture<RuntimeConnection.DebugReply> debugStepSource(
                DebugInspection.Step step) {
            commands.add("step:" + step);
            return CompletableFuture.completedFuture(new RuntimeConnection.Accepted());
        }

        public CompletableFuture<RuntimeConnection.DebugReply> debugWrite(
                boolean local, long frame, long slot, String type, String value) {
            return writeReply;
        }

        public CompletableFuture<RuntimeConnection.DebugReply> debugStepFrame() {
            commands.add("frame");
            return CompletableFuture.completedFuture(new RuntimeConnection.Accepted());
        }

        public void onDebugStop(java.util.function.Consumer<RuntimeConnection.DebugStop> listener) {
            debugStop = listener;
        }

        Exception stopFailure;

        public CompletableFuture<Integer> completion() {
            return exit;
        }

        public CompletableFuture<Void> startExecution() {
            commands.add("start");
            if (stopOnStart) debugStop.accept(new RuntimeConnection.DebugStop(2, 7));
            return CompletableFuture.completedFuture(null);
        }

        public CompletableFuture<Void> pause() {
            commands.add("pause");
            return CompletableFuture.completedFuture(null);
        }

        public CompletableFuture<Void> resume() {
            commands.add("resume");
            if (stopOnResume) debugStop.accept(new RuntimeConnection.DebugStop(4, 7));
            return CompletableFuture.completedFuture(null);
        }

        public CompletableFuture<Void> stopAsync() {
            if (refuse)
                return CompletableFuture.failedFuture(
                        new RuntimeStopRefusedException("Save first"));
            if (stopFailure != null) return CompletableFuture.failedFuture(stopFailure);
            exit.complete(0);
            return CompletableFuture.completedFuture(null);
        }

        public void close() {
            stopAsync().join();
        }
    }

    private static <T> OperationHandle<T> done(T value) {
        var operations = new ControlledOperations();
        var h = operations.submit("done", () -> value);
        operations.last.finish();
        return h;
    }

    private Shipper shipper() {
        return (p, l) ->
                done(
                        new ShipperPrepareResult(
                                ShipperPreparationStatus.SUCCESS,
                                List.of(),
                                root.resolve("manifest.json"),
                                List.of(),
                                List.of()));
    }

    private RuntimeGateway gateway(Connection connection) {
        return (p, s, l) -> connection;
    }

    private ProjectReference project() {
        return new ProjectReference("Game", "1", "pbs", 1, ProjectTarget.Game, root);
    }

    @Test
    void breakpointNotificationsDuringStartAndResumeRemainPaused() {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        connection.stopOnStart = true;
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        shipper(),
                        gateway(connection),
                        ops,
                        new ProjectAccessRegistry(),
                        PlayOptions.PERSISTENT);
        controller.play();
        ops.last.finish();
        assertEquals(ExecutionState.PAUSED, state.snapshot().state());
        connection.stopOnResume = true;
        controller.resume();
        ops.last.finish();
        assertEquals(ExecutionState.PAUSED, state.snapshot().state());
        var stopped = controller.stopAsync();
        ops.last.finish();
        stopped.toCompletableFuture().join();
    }

    @Test
    void unsupportedDebugHostIsStoppedWithoutStartingOrClaimingSuccess() {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        shipper(),
                        gateway(connection),
                        ops,
                        new ProjectAccessRegistry(),
                        new PlayOptions(false, true));
        controller.play();
        ops.last.finish();
        assertTrue(connection.commands.isEmpty());
        assertTrue(connection.exit.isDone());
        assertEquals(ExecutionState.RUNTIME_FAILED, state.snapshot().state());
        assertFalse(controller.ownsExecution());
    }

    @Test
    void debugPlayConfirmsBreakpointBeforeStartingAndTracksItsHit() {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        connection.debugSupported = true;
        connection.programDigest = "ab".repeat(32);
        String text = "one\n",
                revision = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var source =
                new ExecutionSources.Source(
                        3,
                        0,
                        root.resolve("src/main.pbs").toString(),
                        "src/main.pbs",
                        "source",
                        revision,
                        text);
        var capture = new ExecutionSources("build", connection.programDigest, Map.of(3, source));
        var ref =
                new ProjectLocalStudioState.CodeDocumentRef(
                        ProjectLocalStudioState.CodeDocumentRef.Kind.FILE, "src/main.pbs");
        var point = new ProjectLocalStudioState.CodeBreakpoint(ref, revision, 1, true);
        Shipper build =
                (p, l) ->
                        done(
                                new ShipperPrepareResult(
                                                ShipperPreparationStatus.SUCCESS,
                                                List.of(),
                                                root.resolve("manifest.json"),
                                                List.of(),
                                                List.of())
                                        .withExecutionSources(capture));
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        build,
                        gateway(connection),
                        ops,
                        new ProjectAccessRegistry(),
                        new PlayOptions(false, true, List.of(point)));
        controller.play();
        ops.last.finish();
        assertEquals(List.of("mappings", "breakpoint", "start"), connection.commands);
        assertEquals(
                DebugBreakpointBinding.Status.CONFIRMED,
                state.snapshot().breakpoints().getFirst().status());
        connection.debugStop.accept(new RuntimeConnection.DebugStop(2, 2));
        assertEquals(ExecutionState.PAUSED, state.snapshot().state());
        assertEquals(
                DebugBreakpointBinding.Status.HIT,
                state.snapshot().breakpoints().getFirst().status());
        controller.stepFrame();
        ops.last.finish();
        assertEquals(ExecutionState.RESUMING, state.snapshot().state());
        connection.debugStop.accept(
                new RuntimeConnection.DebugStop(
                        4, 8, RuntimeConnection.DebugStopReason.FRAME_COMPLETE));
        assertEquals(ExecutionState.PAUSED, state.snapshot().state());
        assertEquals(
                DebugBreakpointBinding.Status.CONFIRMED,
                state.snapshot().breakpoints().getFirst().status());
        controller.resume();
        ops.last.finish();
        assertEquals(
                DebugBreakpointBinding.Status.CONFIRMED,
                state.snapshot().breakpoints().getFirst().status());
        var stopped = controller.stopAsync();
        ops.last.finish();
        stopped.toCompletableFuture().join();
        assertTrue(state.snapshot().breakpoints().isEmpty());
    }

    @Test
    void installedSourceChangeReconcilesAndRemovesItsRuntimeBreakpoint() throws Exception {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        connection.debugSupported = true;
        connection.programDigest = "ab".repeat(32);
        var ref =
                new ProjectLocalStudioState.CodeDocumentRef(
                        ProjectLocalStudioState.CodeDocumentRef.Kind.INSTALLED, "core-opaque");
        var revision = ExecutionSources.digest("one\n".getBytes(StandardCharsets.UTF_8));
        var path = Path.of("/virtual/stdlib/core/test/main.pbs");
        var source =
                new ExecutionSources.Source(
                        3,
                        0,
                        path.toString(),
                        "@stdlib/core/test/main.pbs",
                        "sdk",
                        revision,
                        "one\n",
                        ref);
        var capture = new ExecutionSources("build", connection.programDigest, Map.of(3, source));
        var point = new ProjectLocalStudioState.CodeBreakpoint(ref, revision, 1, true);
        var observation = new AtomicReference<Runnable>();
        var current = new AtomicReference<>(revision);
        var gateway =
                new RuntimeGateway() {
                    public RuntimeConnection start(
                            ProjectReference p,
                            ProjectLocalStudioSetup s,
                            Consumer<RuntimeLogEntry> logs) {
                        return connection;
                    }

                    public Optional<InstalledSourceIdentity> resolveInstalledSource(
                            ProjectReference project,
                            ProjectLocalStudioState.CodeDocumentRef requested,
                            BooleanSupplier cancelled) {
                        return Optional.of(new InstalledSourceIdentity(path, current.get()));
                    }

                    public AutoCloseable observeInstalledSources(
                            ProjectReference project,
                            Set<ProjectLocalStudioState.CodeDocumentRef> refs,
                            Runnable changed) {
                        assertEquals(Set.of(ref), refs);
                        observation.set(changed);
                        return () -> observation.set(null);
                    }
                };
        Shipper build =
                (p, l) ->
                        done(
                                new ShipperPrepareResult(
                                                ShipperPreparationStatus.SUCCESS,
                                                List.of(),
                                                root.resolve("manifest.json"),
                                                List.of(),
                                                List.of())
                                        .withExecutionSources(capture));
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        build,
                        gateway,
                        ops,
                        new ProjectAccessRegistry(),
                        new PlayOptions(false, true, List.of(point)));
        controller.play();
        ops.last.finish();
        assertEquals(Set.of(2L), connection.installed);
        var reconciled = new CompletableFuture<DebugBreakpointBinding>();
        try (var subscription =
                state.subscribe(snapshot ->
                        snapshot.breakpoints().stream()
                                .filter(binding ->
                                        binding.status()
                                                == DebugBreakpointBinding.Status.SOURCE_CHANGED)
                                .findFirst()
                                .ifPresent(reconciled::complete))) {
            current.set("ee".repeat(32));
            observation.get().run();
            assertEquals(point, reconciled.get(5, TimeUnit.SECONDS).intent());
            assertTrue(connection.installed.isEmpty());
        } finally {
            var stopped = controller.stopAsync();
            ops.last.finish();
            stopped.toCompletableFuture().join();
        }
        assertNull(observation.get());
    }

    @EnabledOnOs({OS.LINUX, OS.MAC})
    @ParameterizedTest
    @EnumSource(
            value = ProjectLocalStudioState.CodeDocumentRef.Kind.class,
            names = {"FILE", "SOLUTION"})
    void dependencyRevisionChangeRemovesBreakpointWithoutNewEditorIntent(
            ProjectLocalStudioState.CodeDocumentRef.Kind origin) throws Exception {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        connection.debugSupported = true;
        connection.programDigest = "ab".repeat(32);
        String text = "one\n";
        var path = Files.writeString(root.resolve("dependency.pbs"), text).toRealPath();
        var ref =
                new ProjectLocalStudioState.CodeDocumentRef(
                        ProjectLocalStudioState.CodeDocumentRef.Kind.SOLUTION, path.toString());
        var revision = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var source =
                new ExecutionSources.Source(
                        3, 1, path.toString(), "@lib:main.pbs", "dependency", revision, text, ref);
        var capture = new ExecutionSources("build", connection.programDigest, Map.of(3, source));
        var editorRef =
                origin == ProjectLocalStudioState.CodeDocumentRef.Kind.FILE
                        ? new ProjectLocalStudioState.CodeDocumentRef(origin, "dependency.pbs")
                        : ref;
        var point = new ProjectLocalStudioState.CodeBreakpoint(editorRef, revision, 1, true);
        Shipper build =
                (p, l) ->
                        done(
                                new ShipperPrepareResult(
                                                ShipperPreparationStatus.SUCCESS,
                                                List.of(),
                                                root.resolve("manifest.json"),
                                                List.of(),
                                                List.of())
                                        .withExecutionSources(capture));
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        build,
                        gateway(connection),
                        ops,
                        new ProjectAccessRegistry(),
                        new PlayOptions(false, true, List.of(point)));
        controller.play();
        ops.last.finish();
        assertEquals(Set.of(2L), connection.installed);
        var removed = new CompletableFuture<DebugBreakpointBinding>();
        try (var subscription =
                state.subscribe(snapshot ->
                        snapshot.breakpoints().stream()
                                .filter(binding ->
                                        binding.status()
                                                == DebugBreakpointBinding.Status.SOURCE_CHANGED)
                                .findFirst()
                                .ifPresent(removed::complete))) {
            Files.writeString(path, "two\n");
            assertEquals(point, removed.get(8, TimeUnit.SECONDS).intent());
            assertTrue(connection.installed.isEmpty());
        } finally {
            var stopped = controller.stopAsync();
            ops.last.finish();
            stopped.toCompletableFuture().join();
        }
    }

    @Test
    void lateMemoryResponsesAreDiscardedAfterFrameReselectionAndResume() {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        connection.debugSupported = true;
        connection.programDigest = "ab".repeat(32);
        var capture = new ExecutionSources("build", connection.programDigest, Map.of());
        Shipper build =
                (p, l) ->
                        done(
                                new ShipperPrepareResult(
                                                ShipperPreparationStatus.SUCCESS,
                                                List.of(),
                                                root.resolve("manifest.json"),
                                                List.of(),
                                                List.of())
                                        .withExecutionSources(capture));
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        build,
                        gateway(connection),
                        ops,
                        new ProjectAccessRegistry(),
                        new PlayOptions(false, true));
        controller.play();
        ops.last.finish();
        connection.debugStop.accept(new RuntimeConnection.DebugStop(2, 2));
        RuntimeConnection.DebugReply response =
                new RuntimeConnection.Values(
                        0, 1, 16, null, List.of(new RuntimeConnection.Value("int32", "7", false)));
        connection.globalsReply = new CompletableFuture<>();
        var first = controller.debugMemory(true, 0, 1).toCompletableFuture();
        controller.selectDebugFrame(1);
        controller.selectDebugFrame(0);
        connection.globalsReply.complete(response);
        assertThrows(CompletionException.class, first::join);
        connection.globalsReply = new CompletableFuture<>();
        var second = controller.debugMemory(true, 0, 1).toCompletableFuture();
        controller.resume();
        ops.last.finish();
        connection.globalsReply.complete(response);
        assertThrows(CompletionException.class, second::join);
        var stopped = controller.stopAsync();
        ops.last.finish();
        stopped.toCompletableFuture().join();
    }

    @Test
    void sourceStepSkipsSameLineButHonorsBreakpoints() throws Exception {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        connection.debugSupported = true;
        connection.programDigest = "ab".repeat(32);
        String text = "first call\nnext line\n",
                revision = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var source =
                new ExecutionSources.Source(
                        3,
                        0,
                        root.resolve("src/main.pbs").toString(),
                        "src/main.pbs",
                        "source",
                        revision,
                        text);
        var capture = new ExecutionSources("build", connection.programDigest, Map.of(3, source));
        Shipper build =
                (p, l) ->
                        done(
                                new ShipperPrepareResult(
                                                ShipperPreparationStatus.SUCCESS,
                                                List.of(),
                                                root.resolve("manifest.json"),
                                                List.of(),
                                                List.of())
                                        .withExecutionSources(capture));
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        build,
                        gateway(connection),
                        ops,
                        new ProjectAccessRegistry(),
                        new PlayOptions(false, true));
        controller.play();
        ops.last.finish();
        connection.debugStop.accept(new RuntimeConnection.DebugStop(2, 2));
        connection.framesReply = framePage(0);
        controller.debugFrames(0, 1).toCompletableFuture().get(5, TimeUnit.SECONDS);
        controller.stepSource(DebugInspection.Step.INTO);
        ops.last.finish();
        connection.framesReply = framePage(6);
        connection.debugStop.accept(
                new RuntimeConnection.DebugStop(
                        3, 3, RuntimeConnection.DebugStopReason.SOURCE_COMPLETE));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (Collections.frequency(connection.commands, "step:INTO") < 2
                && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(2, Collections.frequency(connection.commands, "step:INTO"));
        assertEquals(ExecutionState.RESUMING, state.snapshot().state());
        connection.debugStop.accept(
                new RuntimeConnection.DebugStop(
                        4, 4, RuntimeConnection.DebugStopReason.BREAKPOINT));
        assertEquals(ExecutionState.PAUSED, state.snapshot().state());
        var stopped = controller.stopAsync();
        ops.last.finish();
        stopped.toCompletableFuture().join();
    }

    private static RuntimeConnection.DebugReply framePage(int offset) {
        return new RuntimeConnection.Frames(
                0,
                1,
                16,
                List.of(
                        new RuntimeConnection.Frame(
                                0,
                                1,
                                "f",
                                false,
                                2,
                                0,
                                new RuntimeConnection.Span(3, offset, offset + 1))));
    }

    @Test
    void writeRequiresAnObservedScalarAndInvalidatesEarlierReads() {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        connection.debugSupported = true;
        connection.writeSupported = true;
        connection.programDigest = "ab".repeat(32);
        var capture =
                new ExecutionSources(
                        "build",
                        connection.programDigest,
                        Map.of(),
                        List.of(),
                        Map.of(0, "score"),
                        Map.of(0, "int"));
        Shipper build =
                (p, l) ->
                        done(
                                new ShipperPrepareResult(
                                                ShipperPreparationStatus.SUCCESS,
                                                List.of(),
                                                root.resolve("manifest.json"),
                                                List.of(),
                                                List.of())
                                        .withExecutionSources(capture));
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        build,
                        gateway(connection),
                        ops,
                        new ProjectAccessRegistry(),
                        new PlayOptions(false, true));
        controller.play();
        ops.last.finish();
        connection.debugStop.accept(new RuntimeConnection.DebugStop(2, 2));
        assertThrows(
                IllegalStateException.class,
                () -> controller.writeDebugMemory(true, 0, "int32", "9"));
        RuntimeConnection.DebugReply response =
                new RuntimeConnection.Values(
                        0, 1, 16, null, List.of(new RuntimeConnection.Value("int32", "7", false)));
        connection.globalsReply = CompletableFuture.completedFuture(response);
        assertTrue(
                controller
                        .debugMemory(true, 0, 1)
                        .toCompletableFuture()
                        .join()
                        .values()
                        .getFirst()
                        .editable());
        connection.globalsReply = new CompletableFuture<>();
        var old = controller.debugMemory(true, 0, 1).toCompletableFuture();
        connection.writeReply = new CompletableFuture<>();
        var write = controller.writeDebugMemory(true, 0, "int32", "9").toCompletableFuture();
        connection.globalsReply.complete(response);
        assertThrows(CompletionException.class, old::join);
        controller.resume();
        ops.last.finish();
        connection.writeReply.complete(new RuntimeConnection.Written(false, 0, 0));
        assertThrows(CompletionException.class, write::join);
        var stopped = controller.stopAsync();
        ops.last.finish();
        stopped.toCompletableFuture().join();
    }

    @Test
    void changingBreakpointsWhileRunningReconcilesTheHostSet() {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        connection.debugSupported = true;
        connection.programDigest = "ab".repeat(32);
        String text = "one\n",
                revision = ExecutionSources.digest(text.getBytes(StandardCharsets.UTF_8));
        var source =
                new ExecutionSources.Source(
                        3,
                        0,
                        root.resolve("src/main.pbs").toString(),
                        "src/main.pbs",
                        "source",
                        revision,
                        text);
        var capture = new ExecutionSources("build", connection.programDigest, Map.of(3, source));
        var ref =
                new ProjectLocalStudioState.CodeDocumentRef(
                        ProjectLocalStudioState.CodeDocumentRef.Kind.FILE, "src/main.pbs");
        var point = new ProjectLocalStudioState.CodeBreakpoint(ref, revision, 1, true);
        Shipper build =
                (p, l) ->
                        done(
                                new ShipperPrepareResult(
                                                ShipperPreparationStatus.SUCCESS,
                                                List.of(),
                                                root.resolve("manifest.json"),
                                                List.of(),
                                                List.of())
                                        .withExecutionSources(capture));
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        build,
                        gateway(connection),
                        ops,
                        new ProjectAccessRegistry(),
                        new PlayOptions(false, true));
        controller.play();
        ops.last.finish();
        controller.updateDebugBreakpoints(List.of(point)).toCompletableFuture().join();
        assertEquals(Set.of(2L), connection.installed);
        assertEquals(
                DebugBreakpointBinding.Status.CONFIRMED,
                state.snapshot().breakpoints().getFirst().status());
        controller.updateDebugBreakpoints(List.of()).toCompletableFuture().join();
        assertTrue(connection.installed.isEmpty());
        assertTrue(state.snapshot().breakpoints().isEmpty());
        var stopped = controller.stopAsync();
        ops.last.finish();
        stopped.toCompletableFuture().join();
    }

    @Test
    void failedCaptureCannotLaunchAnotherRuntimeOrEraseThePreviousDiagnostic() {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        var launches = new AtomicInteger();
        var builds = new AtomicInteger();
        Shipper preparation =
                (p, l) -> {
                    if (builds.incrementAndGet() > 1)
                        throw new IllegalStateException(
                                "Execution source capture unavailable: capture byte limit");
                    return done(
                            new ShipperPrepareResult(
                                    ShipperPreparationStatus.SUCCESS,
                                    List.of(),
                                    root.resolve("manifest.json"),
                                    List.of(),
                                    List.of()));
                };
        RuntimeGateway runtime =
                (p, s, l) -> {
                    launches.incrementAndGet();
                    return connection;
                };
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        preparation,
                        runtime,
                        ops,
                        new ProjectAccessRegistry(),
                        PlayOptions.PERSISTENT);
        controller.play();
        ops.last.finish();
        connection.exit.completeExceptionally(new IOException("previous execution fault"));
        var previous = state.snapshot().diagnostics().getFirst();
        controller.play();
        ops.last.finish();
        assertEquals(1, launches.get());
        assertEquals(ExecutionState.PREPARE_FAILED, state.snapshot().state());
        assertEquals("preparation", state.snapshot().diagnostics().getFirst().fault().kind());
        assertTrue(
                state.snapshot()
                        .diagnostics()
                        .getFirst()
                        .fault()
                        .message()
                        .contains("capture byte limit"));
        assertEquals(previous, state.snapshot().diagnostics().getLast());
        assertFalse(controller.ownsExecution());
    }

    @Test
    void buildAndLaunchReceiveTheSameFrozenEffectiveRuntime() {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        var effective = new ProjectLocalStudioSetup("global-runtime", null);
        Shipper preparation =
                new Shipper() {
                    public OperationHandle<ShipperPrepareResult> prepare(
                            ProjectReference p, Consumer<ShipperLogEntry> logs) {
                        throw new AssertionError("Interactive build must receive effective setup");
                    }

                    public OperationHandle<ShipperPrepareResult> prepare(
                            ProjectReference p,
                            ProjectLocalStudioSetup setup,
                            Consumer<ShipperLogEntry> logs) {
                        assertSame(effective, setup);
                        return done(
                                new ShipperPrepareResult(
                                        ShipperPreparationStatus.SUCCESS,
                                        List.of(),
                                        root.resolve("manifest.json"),
                                        List.of(),
                                        List.of()));
                    }
                };
        RuntimeGateway runtime =
                (p, setup, logs) -> {
                    assertSame(effective, setup);
                    return connection;
                };
        var controller =
                new InteractiveExecutionController(
                        project(),
                        effective,
                        state,
                        preparation,
                        runtime,
                        ops,
                        new ProjectAccessRegistry(),
                        PlayOptions.PERSISTENT);
        controller.play();
        ops.last.finish();
        assertEquals(ExecutionState.RUNNING, state.snapshot().state());
        var stop = controller.stopAsync();
        ops.last.finish();
        stop.toCompletableFuture().join();
    }

    @Test
    void failedConnectionReleasesAuthorityAfterCompletionAndAllowsAnotherAttempt() {
        var ops = new ControlledOperations();
        var authority = new DefaultAutomationSession(root, ops);
        var access = new ProjectAccessRegistry();
        access.register(root, authority::enterManual, () -> true, authority);
        var state = new DefaultExecutionSession();
        var first = new Connection();
        var second = new Connection();
        var calls = new AtomicInteger();
        RuntimeGateway runtime = (p, s, l) -> calls.getAndIncrement() == 0 ? first : second;
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        shipper(),
                        runtime,
                        ops,
                        access,
                        PlayOptions.PERSISTENT);
        controller.play();
        ops.last.finish();
        assertTrue(controller.ownsExecution());
        first.exit.completeExceptionally(new IOException("video disconnected"));
        assertEquals(ExecutionState.RUNTIME_FAILED, state.snapshot().state());
        assertFalse(controller.ownsExecution());
        try (var lease = access.enterManual(root)) {}
        assertTrue(
                state.snapshot().logs().stream()
                        .anyMatch(log -> log.message().contains("video disconnected")));
        controller.play();
        ops.last.finish();
        assertEquals(ExecutionState.RUNNING, state.snapshot().state());
        var stopped = controller.stopAsync();
        ops.last.finish();
        stopped.toCompletableFuture().join();
        assertFalse(controller.ownsExecution());
    }

    @Test
    void pauseAndRefusedStopRetainOwnershipUntilProcessActuallyEnds() {
        var ops = new ControlledOperations();
        var authority = new DefaultAutomationSession(root, ops);
        var access = new ProjectAccessRegistry();
        access.register(root, authority::enterManual, () -> true, authority);
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        shipper(),
                        gateway(connection),
                        ops,
                        access,
                        PlayOptions.PERSISTENT);
        controller.play();
        ops.last.finish();
        assertEquals(ExecutionState.RUNNING, state.snapshot().state());
        controller.pause();
        ops.last.finish();
        assertEquals(ExecutionState.PAUSED, state.snapshot().state());
        assertThrows(ControlDeniedException.class, () -> access.enterManual(root));
        controller.resume();
        ops.last.finish();
        assertEquals(ExecutionState.RUNNING, state.snapshot().state());
        connection.refuse = true;
        var refused = controller.stopAsync();
        ops.last.finish();
        assertThrows(CompletionException.class, () -> refused.toCompletableFuture().join());
        assertEquals(ExecutionState.PAUSED, state.snapshot().state());
        assertFalse(connection.exit.isDone());
        assertThrows(ControlDeniedException.class, () -> access.enterManual(root));
        connection.refuse = false;
        var stop = controller.stopAsync();
        ops.last.finish();
        stop.toCompletableFuture().join();
        assertEquals(ExecutionState.STOPPED, state.snapshot().state());
        try (var edit = access.enterManual(root)) {
            assertEquals(1, authority.snapshot().manualOperations());
        }
    }

    @Test
    void failedStopKeepsExecutionAuthorityUntilProcessExit() {
        var ops = new ControlledOperations();
        var authority = new DefaultAutomationSession(root, ops);
        var access = new ProjectAccessRegistry();
        access.register(root, authority::enterManual, () -> true, authority);
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        shipper(),
                        gateway(connection),
                        ops,
                        access,
                        PlayOptions.PERSISTENT);
        controller.play();
        ops.last.finish();
        connection.stopFailure = new TimeoutException("Runtime termination is not confirmed");

        var stop = controller.stopAsync();
        ops.last.finish();
        var failure =
                assertThrows(CompletionException.class, () -> stop.toCompletableFuture().join());
        assertSame(connection.stopFailure, failure.getCause());
        assertEquals(ExecutionState.RUNTIME_FAILED, state.snapshot().state());
        assertFalse(connection.completion().isDone());
        assertTrue(controller.ownsExecution());
        assertThrows(ControlDeniedException.class, () -> access.enterManual(root));

        connection.exit.completeExceptionally(connection.stopFailure);
        assertFalse(controller.ownsExecution());
        try (var edit = access.enterManual(root)) {
            assertEquals(1, authority.snapshot().manualOperations());
        }
    }

    @Test
    void focusLostDuringStartupPausesBeforeArmingTheGame() throws Exception {
        var ops = new ControlledOperations();
        var state = new DefaultExecutionSession();
        var connection = new Connection();
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        RuntimeGateway gateway =
                (p, s, l) -> {
                    entered.countDown();
                    assertTrue(proceed.await(2, TimeUnit.SECONDS));
                    return connection;
                };
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        shipper(),
                        gateway,
                        ops,
                        new ProjectAccessRegistry(),
                        PlayOptions.PERSISTENT);
        controller.play();
        var play = ops.last;
        var running = CompletableFuture.runAsync(play::finish);
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        controller.pause();
        var pause = ops.last;
        proceed.countDown();
        running.get(2, TimeUnit.SECONDS);
        pause.finish();
        assertEquals(List.of("pause", "start"), connection.commands);
        assertEquals(ExecutionState.PAUSED, state.snapshot().state());
        var stopped = controller.stopAsync();
        ops.last.finish();
        stopped.toCompletableFuture().join();
    }

    @Test
    void cancelledPreparationKeepsOwnershipUntilWriterActuallyTerminates() throws Exception {
        var ops = new ControlledOperations();
        var prepOps = new ControlledOperations();
        var authority = new DefaultAutomationSession(root, ops);
        var access = new ProjectAccessRegistry();
        access.register(root, authority::enterManual, () -> true, authority);
        var entered = new CountDownLatch(1);
        var state = new DefaultExecutionSession();
        Shipper preparation =
                (p, l) -> {
                    var h =
                            access.submitManual(
                                    root,
                                    prepOps,
                                    "prepare",
                                    () ->
                                            new ShipperPrepareResult(
                                                    ShipperPreparationStatus.SUCCESS,
                                                    List.of(),
                                                    root.resolve("manifest.json"),
                                                    List.of(),
                                                    List.of()));
                    entered.countDown();
                    return h;
                };
        RuntimeGateway runtime =
                (p, s, l) -> {
                    throw new AssertionError("Cancelled preparation must not start runtime");
                };
        var controller =
                new InteractiveExecutionController(
                        project(),
                        ProjectLocalStudioSetup.defaults(),
                        state,
                        preparation,
                        runtime,
                        ops,
                        access,
                        PlayOptions.PERSISTENT);
        controller.play();
        var play = ops.last;
        var running = CompletableFuture.runAsync(play::finish);
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        var stop = controller.stopAsync();
        var stopper = ops.last;
        prepOps.last.completed.completeExceptionally(new CancellationException());
        assertThrows(ControlDeniedException.class, () -> access.enterManual(root));
        assertFalse(running.isDone());
        assertEquals(ExecutionState.STOPPING, state.snapshot().state());
        prepOps.last.finish();
        running.get(2, TimeUnit.SECONDS);
        stopper.finish();
        stop.toCompletableFuture().join();
        assertEquals(ExecutionState.STOPPED, state.snapshot().state());
        try (var editing = access.enterManual(root)) {
            assertEquals(1, authority.snapshot().manualOperations());
        }
    }
}
