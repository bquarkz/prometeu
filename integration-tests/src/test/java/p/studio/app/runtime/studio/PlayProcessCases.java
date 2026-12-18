package p.studio.app.runtime.studio;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.runtime.studio.StudioWire.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.ByteString;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.TreeSet;
import java.util.concurrent.*;
import p.packer.Packer;
import p.studio.api.execution.DebugInspection;
import p.studio.api.execution.ExecutionFrame;
import p.studio.api.execution.LogHealth;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.app.compiler.CompilerBuildGatewayAdapter;
import p.studio.app.compiler.InstalledCompilerGateway;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.app.runtime.studio.StudioWire.Reader;
import p.studio.app.runtime.studio.StudioWire.Writer;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.runtime.RuntimeConnection;
import p.studio.core.runtime.RuntimeConnection.DebugStop;
import p.studio.core.shipper.StudioShipperService;
import p.studio.runtime.play.PlayProtocol;

/** Java adapter against the actual Rust host and an existing native cartridge. */
public class PlayProcessCases {
    public void sourceStepsFollowNestedCallsInTheOwnedPlayVm(Path root) throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"step-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        String text =
                "fn inner() -> int { return 7; }\nfn outer() -> int { let x = inner(); return x + 1; }\n[Frame] fn frame() -> void { let v = outer(); }\n";
        Files.writeString(root.resolve("src/main.pbs"), text);
        var mapper = new ObjectMapper();
        var project =
                new ProjectCatalogService(root, mapper, new ProjectLocalStudioSetupStore(mapper))
                        .openProject(root);
        try (var workers = Executors.newFixedThreadPool(2);
                var packer = Packer.bootstrap(mapper, e -> {})) {
            var shipper =
                    new StudioShipperService(
                                    new CompilerBuildGatewayAdapter(),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    InstalledNativePacker.create(packer.workspaceService(), mapper))
                            .withManifestExecution(InstalledNativePacker.manifest())
                            .withProjectSetup(ignored ->
                                    new ProjectLocalStudioSetup(
                                            System.getProperty("studio.test.runtimeInstall"),
                                            null));
            var build =
                    shipper.prepare(project, e -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            int file =
                    build.executionSources().sources().values().stream()
                            .filter(s -> s.path().endsWith("main.pbs"))
                            .findFirst()
                            .orElseThrow()
                            .fileId();
            try (var nativeRun = new Native(root.resolve("build"), null)) {
                assertNotNull(nativeRun.connection, nativeRun.faults.toString());
                var candidates = new TreeSet<Long>();
                int frameOffset = text.indexOf("[Frame]");
                for (int start = 0; start < 100000; start += 16) {
                    var page =
                            ((RuntimeConnection.Mappings)
                                            nativeRun
                                                    .connection
                                                    .debugMappings(start, 16)
                                                    .get(3, TimeUnit.SECONDS))
                                    .values();
                    for (var mapping : page)
                        if (mapping.span().file() == file && mapping.span().start() >= frameOffset)
                            candidates.add(mapping.pc());
                    if (page.size() < 16) break;
                }
                assertFalse(candidates.isEmpty(), "Frame needs mapped instructions");
                long pc = candidates.first();
                nativeRun.connection.debugBreakpoint(pc, true).get(3, TimeUnit.SECONDS);
                var stop = new CompletableFuture<DebugStop>();
                nativeRun.connection.onDebugStop(stop::complete);
                nativeRun.connection.startExecution().get(3, TimeUnit.SECONDS);
                assertEquals(pc, stop.get(5, TimeUnit.SECONDS).pc());
                nativeRun.connection.debugBreakpoint(pc, false).get(3, TimeUnit.SECONDS);
                long depth =
                        ((RuntimeConnection.Frames)
                                        nativeRun
                                                .connection
                                                .debugFrames(0, 16)
                                                .get(3, TimeUnit.SECONDS))
                                .total();
                for (int i = 0; i < 30 && depth < 3; i++) {
                    assertEquals(
                            RuntimeConnection.DebugStopReason.SOURCE_COMPLETE,
                            sourceStep(nativeRun, DebugInspection.Step.INTO).reason());
                    depth =
                            ((RuntimeConnection.Frames)
                                            nativeRun
                                                    .connection
                                                    .debugFrames(0, 16)
                                                    .get(3, TimeUnit.SECONDS))
                                    .total();
                }
                assertTrue(depth >= 3, "Step into should reach nested calls");
                long innerDepth = depth;
                assertEquals(
                        RuntimeConnection.DebugStopReason.SOURCE_COMPLETE,
                        sourceStep(nativeRun, DebugInspection.Step.OVER).reason());
                depth =
                        ((RuntimeConnection.Frames)
                                        nativeRun
                                                .connection
                                                .debugFrames(0, 16)
                                                .get(3, TimeUnit.SECONDS))
                                .total();
                assertTrue(depth <= innerDepth);
                assertTrue(depth >= 2);
                assertEquals(
                        RuntimeConnection.DebugStopReason.SOURCE_COMPLETE,
                        sourceStep(nativeRun, DebugInspection.Step.OUT).reason());
                long callerDepth =
                        ((RuntimeConnection.Frames)
                                        nativeRun
                                                .connection
                                                .debugFrames(0, 16)
                                                .get(3, TimeUnit.SECONDS))
                                .total();
                assertTrue(callerDepth < depth, "Step out must return to the caller");
                nativeRun.connection.stopAsync().get(5, TimeUnit.SECONDS);
            }
        }
    }

    public void typedDebugRejectsStaleEpoch() throws Exception {
        try (var run =
                new Native(
                        Path.of(System.getProperty("studio.test.studioCartridge")), null, true)) {
            var writer = new Writer(run.control.getOutputStream());
            writer.send(
                    PlayProtocol.Envelope.newBuilder()
                            .setPing(PlayProtocol.Empty.getDefaultInstance()));
            var pong = run.rawControl.receive();
            assertTrue(pong.hasPong());
            long epoch = pong.getPong().getEpoch();
            writer.send(
                    PlayProtocol.Envelope.newBuilder()
                            .setRequest(51)
                            .setDebugRequest(
                                    PlayProtocol.DebugRequest.newBuilder()
                                            .setEpoch(epoch + 1)
                                            .setMappings(
                                                    PlayProtocol.DebugPageRequest.newBuilder()
                                                            .setCount(1))));
            var stale = run.rawControl.receive();
            assertEquals(51, stale.getRequest());
            assertTrue(stale.hasDebugResponse());
            assertEquals("stale_epoch", stale.getDebugResponse().getError());
            writer.send(
                    PlayProtocol.Envelope.newBuilder()
                            .setRequest(52)
                            .setDebugRequest(
                                    PlayProtocol.DebugRequest.newBuilder()
                                            .setEpoch(epoch)
                                            .setMappings(
                                                    PlayProtocol.DebugPageRequest.newBuilder()
                                                            .setCount(1))));
            var current = run.rawControl.receive();
            assertEquals(52, current.getRequest());
            assertTrue(current.hasDebugResponse());
            assertTrue(
                    current.getDebugResponse().hasMappings()
                            || "symbols_unavailable".equals(current.getDebugResponse().getError()));
        }
    }

    private static DebugStop sourceStep(Native run, DebugInspection.Step step) throws Exception {
        var stopped = new CompletableFuture<DebugStop>();
        run.connection.onDebugStop(stopped::complete);
        run.connection.debugStepSource(step).get(3, TimeUnit.SECONDS);
        return stopped.get(6, TimeUnit.SECONDS);
    }

    public void writesOnlyMatchingPrimitivesInThePausedOwnedVm(Path root) throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"write-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        String text =
                "[Frame] fn frame() -> void {\n let flag = true;\n let n = 7;\n let next = n + 1;\n}\n";
        Files.writeString(root.resolve("src/main.pbs"), text);
        var mapper = new ObjectMapper();
        var project =
                new ProjectCatalogService(root, mapper, new ProjectLocalStudioSetupStore(mapper))
                        .openProject(root);
        try (var workers = Executors.newFixedThreadPool(2);
                var packer = Packer.bootstrap(mapper, e -> {})) {
            var shipper =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(null),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    InstalledNativePacker.create(packer.workspaceService(), mapper))
                            .withManifestExecution(InstalledNativePacker.manifest());
            var build =
                    shipper.prepare(project, e -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            int file =
                    build.executionSources().sources().values().stream()
                            .filter(s -> s.path().endsWith("main.pbs"))
                            .findFirst()
                            .orElseThrow()
                            .fileId();
            try (var run = new Native(root.resolve("build"), null)) {
                assertTrue(run.connection.supportsDebugWrite());
                assertEquals(
                        "not_paused",
                        assertThrows(
                                        ExecutionException.class,
                                        () ->
                                                run.connection
                                                        .debugWrite(true, 0, 0, "boolean", "false")
                                                        .get(3, TimeUnit.SECONDS))
                                .getCause()
                                .getMessage());
                long pc = Long.MAX_VALUE;
                int from = text.indexOf("let next"), to = text.indexOf('\n', from);
                for (int start = 0; start < 100000; start += 16) {
                    var mappings =
                            ((RuntimeConnection.Mappings)
                                            run.connection
                                                    .debugMappings(start, 16)
                                                    .get(3, TimeUnit.SECONDS))
                                    .values();
                    for (var m : mappings)
                        if (m.span().file() == file
                                && m.span().start() >= from
                                && m.span().start() < to) pc = Math.min(pc, m.pc());
                    if (mappings.size() < 16) break;
                }
                assertNotEquals(Long.MAX_VALUE, pc);
                run.connection.debugBreakpoint(pc, true).get(3, TimeUnit.SECONDS);
                var stopped = new CompletableFuture<DebugStop>();
                run.connection.onDebugStop(stopped::complete);
                run.connection.startExecution().get(3, TimeUnit.SECONDS);
                assertEquals(pc, stopped.get(5, TimeUnit.SECONDS).pc());
                var before =
                        ((RuntimeConnection.Values)
                                        run.connection
                                                .debugLocals(0, 0, 16)
                                                .get(3, TimeUnit.SECONDS))
                                .values();
                assertEquals("boolean", before.get(0).type());
                assertEquals("true", before.get(0).value());
                run.connection.debugWrite(true, 0, 0, "boolean", "false").get(3, TimeUnit.SECONDS);
                assertEquals(
                        "false",
                        ((RuntimeConnection.Values)
                                        run.connection
                                                .debugLocals(0, 0, 16)
                                                .get(3, TimeUnit.SECONDS))
                                .values()
                                .get(0)
                                .value());
                assertEquals(
                        "type_mismatch",
                        assertThrows(
                                        ExecutionException.class,
                                        () ->
                                                run.connection
                                                        .debugWrite(true, 0, 0, "int32", "1")
                                                        .get(3, TimeUnit.SECONDS))
                                .getCause()
                                .getMessage());
                assertEquals(
                        "invalid_range",
                        assertThrows(
                                        ExecutionException.class,
                                        () ->
                                                run.connection
                                                        .debugWrite(true, 0, 999, "boolean", "true")
                                                        .get(3, TimeUnit.SECONDS))
                                .getCause()
                                .getMessage());
                run.connection.stopAsync().get(5, TimeUnit.SECONDS);
            }
        }
    }

    public void debugWireInstallsBreakpointBeforeStartAndReadsTheStoppedVm(Path root)
            throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"debug-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                root.resolve("src/main.pbs"), "[Frame] fn frame() -> void { let value = 123; }");
        var mapper = new ObjectMapper();
        var project =
                new ProjectCatalogService(root, mapper, new ProjectLocalStudioSetupStore(mapper))
                        .openProject(root);
        try (var workers = Executors.newFixedThreadPool(2);
                var packer = Packer.bootstrap(mapper, e -> {})) {
            var shipper =
                    new StudioShipperService(
                                    new CompilerBuildGatewayAdapter(),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    InstalledNativePacker.create(packer.workspaceService(), mapper))
                            .withManifestExecution(InstalledNativePacker.manifest())
                            .withProjectSetup(ignored ->
                                    new ProjectLocalStudioSetup(
                                            System.getProperty("studio.test.runtimeInstall"),
                                            null));
            var build =
                    shipper.prepare(project, e -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            int file =
                    build.executionSources().sources().values().stream()
                            .filter(s -> s.path().endsWith("main.pbs"))
                            .findFirst()
                            .orElseThrow()
                            .fileId();
            try (var nativeRun = new Native(root.resolve("build"), null)) {
                assertNotNull(nativeRun.connection, nativeRun.faults.toString());
                assertEquals(
                        "not_paused",
                        assertThrows(
                                        ExecutionException.class,
                                        () ->
                                                nativeRun
                                                        .connection
                                                        .debugGlobals(0, 16)
                                                        .get(3, TimeUnit.SECONDS))
                                .getCause()
                                .getMessage());
                var mappingRequest = nativeRun.connection.debugMappings(0, 1);
                var breakpointRequest = nativeRun.connection.debugBreakpoints(0, 1);
                var firstPage =
                        (RuntimeConnection.Mappings) mappingRequest.get(3, TimeUnit.SECONDS);
                var firstBreakpoints =
                        (RuntimeConnection.Breakpoints) breakpointRequest.get(3, TimeUnit.SECONDS);
                assertEquals(0, firstPage.start());
                assertTrue(firstPage.values().size() <= 1);
                assertEquals(0, firstBreakpoints.start());
                assertEquals(0, firstBreakpoints.total());
                long pc = -1;
                var sourcePcs = new TreeSet<Long>();
                for (int start = 0; start < 100000; start += 16) {
                    var page =
                            ((RuntimeConnection.Mappings)
                                            nativeRun
                                                    .connection
                                                    .debugMappings(start, 16)
                                                    .get(3, TimeUnit.SECONDS))
                                    .values();
                    for (var mapping : page)
                        if (mapping.span().file() == file) sourcePcs.add(mapping.pc());
                    if (page.size() < 16) break;
                }
                if (!sourcePcs.isEmpty()) pc = sourcePcs.first();
                assertTrue(pc >= 0, "Program must provide a source mapping");
                var accepted =
                        (RuntimeConnection.Breakpoint)
                                nativeRun
                                        .connection
                                        .debugBreakpoint(pc, true)
                                        .get(3, TimeUnit.SECONDS);
                assertEquals(pc, accepted.pc());
                assertTrue(accepted.enabled());
                var stop = new CompletableFuture<DebugStop>();
                nativeRun.connection.onDebugStop(stop::complete);
                nativeRun.connection.startExecution().get(3, TimeUnit.SECONDS);
                var hit = stop.get(5, TimeUnit.SECONDS);
                assertEquals(pc, hit.pc());
                var frames =
                        (RuntimeConnection.Frames)
                                nativeRun.connection.debugFrames(0, 16).get(3, TimeUnit.SECONDS);
                assertTrue(frames.values().size() > 0);
                assertEquals(pc, frames.values().get(0).pc());
                var globals =
                        (RuntimeConnection.Values)
                                nativeRun.connection.debugGlobals(0, 16).get(3, TimeUnit.SECONDS);
                assertEquals(16, globals.requested());
                assertTrue(globals.values() != null);
                assertEquals(
                        "invalid_range",
                        assertThrows(
                                        ExecutionException.class,
                                        () ->
                                                nativeRun
                                                        .connection
                                                        .debugGlobals(1000000, 1)
                                                        .get(3, TimeUnit.SECONDS))
                                .getCause()
                                .getMessage());
                assertEquals(
                        "domain_unavailable",
                        assertThrows(
                                        ExecutionException.class,
                                        () ->
                                                nativeRun
                                                        .connection
                                                        .debugLocals(1000000, 0, 1)
                                                        .get(3, TimeUnit.SECONDS))
                                .getCause()
                                .getMessage());
                int slots = (int) frames.values().get(0).slots();
                if (slots > 0) {
                    var locals =
                            (RuntimeConnection.Values)
                                    nativeRun
                                            .connection
                                            .debugLocals(0, 0, Math.min(slots, 16))
                                            .get(3, TimeUnit.SECONDS);
                    assertEquals(0, locals.frame());
                    assertTrue(locals.values().size() > 0);
                }
                var nextPc = sourcePcs.higher(pc);
                assertNotNull(nextPc, "Probe needs another executable source location");
                nativeRun.connection.debugBreakpoint(nextPc, true).get(3, TimeUnit.SECONDS);
                var breakpointDuringStep = new CompletableFuture<DebugStop>();
                nativeRun.connection.onDebugStop(breakpointDuringStep::complete);
                nativeRun.connection.debugStepFrame().get(3, TimeUnit.SECONDS);
                var interrupted = breakpointDuringStep.get(5, TimeUnit.SECONDS);
                assertEquals(RuntimeConnection.DebugStopReason.BREAKPOINT, interrupted.reason());
                assertEquals(nextPc.longValue(), interrupted.pc());
                nativeRun.connection.debugBreakpoint(pc, false).get(3, TimeUnit.SECONDS);
                nativeRun.connection.debugBreakpoint(nextPc, false).get(3, TimeUnit.SECONDS);
                var frameStop = new CompletableFuture<DebugStop>();
                nativeRun.connection.onDebugStop(frameStop::complete);
                nativeRun.connection.debugStepFrame().get(3, TimeUnit.SECONDS);
                assertEquals(
                        RuntimeConnection.DebugStopReason.FRAME_COMPLETE,
                        frameStop.get(5, TimeUnit.SECONDS).reason());
                nativeRun.connection.stopAsync().get(5, TimeUnit.SECONDS);
            }
        }
    }

    public static final class Native implements AutoCloseable {
        final ExecutorService io = Executors.newVirtualThreadPerTaskExecutor();
        final List<String> logs = new CopyOnWriteArrayList<>();
        final List<RuntimeLogEntry> structured = new CopyOnWriteArrayList<>();
        final List<p.studio.api.execution.RuntimeDiagnostic> faults = new CopyOnWriteArrayList<>();
        PlayProtocol.Envelope startup;
        Reader rawControl;
        Process process;
        Socket control, video;
        StudioRuntimeConnection connection;

        Native() throws Exception {
            this(java.nio.file.Path.of(System.getProperty("studio.test.studioCartridge")), null);
            assertNotNull(connection);
        }

        Native(java.nio.file.Path cartridge, String expectedDigest) throws Exception {
            this(cartridge, expectedDigest, ignored -> {}, false);
        }

        public Native(
                java.nio.file.Path cartridge,
                String expectedDigest,
                java.util.function.Consumer<RuntimeLogEntry> beforeAdmission)
                throws Exception {
            this(cartridge, expectedDigest, beforeAdmission, false);
        }

        Native(java.nio.file.Path cartridge, String expectedDigest, boolean raw) throws Exception {
            this(cartridge, expectedDigest, ignored -> {}, raw);
        }

        private Native(
                java.nio.file.Path cartridge,
                String expectedDigest,
                java.util.function.Consumer<RuntimeLogEntry> beforeAdmission,
                boolean raw)
                throws Exception {
            try (ServerSocket c = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
                    ServerSocket v = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
                process =
                        new ProcessBuilder(
                                        System.getProperty("studio.test.studioHost"),
                                        "--studio",
                                        "--run",
                                        cartridge.toString())
                                .start();
                StudioRuntimeGateway.drain(
                        process.getInputStream(), false, e -> logs.add(e.message()), io);
                StudioRuntimeGateway.drain(
                        process.getErrorStream(), true, e -> logs.add(e.message()), io);
                String digest =
                        expectedDigest == null
                                ? p.studio.api.execution.ExecutionSources.digest(
                                        java.nio.file.Files.readAllBytes(
                                                cartridge.resolve("program.pbx")))
                                : expectedDigest;
                byte[] session = new byte[16], token = new byte[32];
                Arrays.fill(session, (byte) 3);
                Arrays.fill(token, (byte) 7);
                try (var input = process.getOutputStream()) {
                    var bootstrap =
                            PlayProtocol.Bootstrap.newBuilder()
                                    .setSession(ByteString.copyFrom(session))
                                    .setToken(ByteString.copyFrom(token))
                                    .setControlPort(c.getLocalPort())
                                    .setVideoPort(v.getLocalPort())
                                    .setDisposable(true)
                                    .setProgramSha256(
                                            ByteString.copyFrom(HexFormat.of().parseHex(digest)));
                    new Writer(input)
                            .send(PlayProtocol.Envelope.newBuilder().setBootstrap(bootstrap));
                }
                c.setSoTimeout(10000);
                v.setSoTimeout(10000);
                control = c.accept();
                video = v.accept();
                control.setSoTimeout(10000);
                video.setSoTimeout(10000);
                Reader cr = new Reader(control.getInputStream()),
                        vr = new Reader(video.getInputStream());
                assertTrue(cr.receive().hasHello());
                assertTrue(vr.receive().hasHello());
                var ready = cr.receive();
                startup = ready;
                if (ready.hasFault()) {
                    faults.add(
                            StudioFaults.decode(
                                    ready.getFault().getValue().toByteArray(), session, digest));
                    return;
                }
                if (ready.hasError()) {
                    faults.add(
                            StudioFaults.decodeHost(
                                    ready.getError().getValue().toByteArray(), session, digest));
                    return;
                }
                assertTrue(ready.hasReady());
                var info = ready.getReady();
                int width = info.getWidth(), height = info.getHeight();
                control.setSoTimeout(0);
                video.setSoTimeout(0);
                assertArrayEquals(
                        HexFormat.of().parseHex(digest), info.getProgramSha256().toByteArray());
                if (raw) {
                    control.setSoTimeout(3000);
                    rawControl = cr;
                    return;
                }
                connection =
                        new StudioRuntimeConnection(
                                process,
                                control,
                                video,
                                cr,
                                vr,
                                session,
                                width,
                                height,
                                digest,
                                info.getRuntimeVersion(),
                                faults::add,
                                e -> {
                                    beforeAdmission.accept(e);
                                    structured.add(e);
                                    logs.add(e.message());
                                },
                                io);
            } catch (Throwable failure) {
                close();
                throw failure;
            }
        }

        public p.studio.core.runtime.RuntimeConnection connection() {
            if (connection == null)
                throw new IllegalStateException("Runtime did not become ready: " + faults);
            return connection;
        }

        ExecutionFrame image() throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (System.nanoTime() < deadline) {
                ExecutionFrame frame = connection.acquireLatestFrame();
                if (frame != null) return frame;
                Thread.sleep(5);
            }
            fail("No complete image: " + logs);
            return null;
        }

        @Override
        public void close() {
            if (process != null && process.isAlive()) process.destroyForcibly();
            StudioRuntimeGateway.close(control);
            StudioRuntimeGateway.close(video);
            if (process != null)
                try {
                    process.waitFor(3, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            if (connection != null)
                try {
                    connection.completion().get(3, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
            io.shutdownNow();
        }
    }

    public void spriteMetricsCrossTheActualFrameChannel(Path root) throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"manifest_version\":2,\"app_id\":\"00000000-0000-4000-8000-00000000002a\",\"identity_sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\",\"name\":\"sprite-metrics-probe\",\"version\":\"1\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"dependencies\":[]}");
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                root.resolve("src/main.pbs"),
                "import { Composer } from @sdk:composer; [Frame] fn frame() -> void { let ignored = Composer.emit_screen_sprite(0, 0, 0, 0, 0, 0, false, false, 0); }");
        var mapper = new ObjectMapper();
        var project =
                new ProjectCatalogService(root, mapper, new ProjectLocalStudioSetupStore(mapper))
                        .openProject(root);
        try (var workers = Executors.newFixedThreadPool(2);
                var packer = Packer.bootstrap(mapper, e -> {})) {
            var shipper =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(null),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    InstalledNativePacker.create(packer.workspaceService(), mapper))
                            .withManifestExecution(InstalledNativePacker.manifest());
            var build =
                    shipper.prepare(project, e -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(30, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            try (var run = new Native(root.resolve("build"), null)) {
                run.connection.startExecution().get(3, TimeUnit.SECONDS);
                try (var frame = run.image()) {
                    var metrics = frame.spriteMetrics();
                    assertNotNull(metrics);
                    assertEquals(1, metrics.submitted());
                    assertEquals(1, metrics.invalid());
                    assertEquals(0, metrics.visible());
                }
                run.connection.stopAsync().get(5, TimeUnit.SECONDS);
            }
        }
    }

    public void differentLoadedProgramIsRejectedBeforeReadyOrStart() throws Exception {
        try (var nativeRun =
                new Native(
                        Path.of(System.getProperty("studio.test.studioCartridge")),
                        "ab".repeat(32))) {
            assertNull(nativeRun.connection);
            assertTrue(nativeRun.startup.hasError());
            assertTrue(
                    nativeRun
                            .faults
                            .getFirst()
                            .message()
                            .contains("differs from prepared compilation"));
            assertNull(nativeRun.faults.getFirst().pc());
        }
    }

    public void liveFramesRemainStableDuringSlowPresentationAndStopIsConfirmed() throws Exception {
        try (var s = new Native()) {
            long pid = s.process.pid();
            s.connection.startExecution().get(3, TimeUnit.SECONDS);
            long first;
            try (var held = s.image()) {
                first = held.frameId();
                byte pixel = held.pixels().get(0);
                Thread.sleep(150);
                assertEquals(pixel, held.pixels().get(0));
                assertNull(s.connection.acquireLatestFrame());
            }
            try (var recent = s.image()) {
                assertTrue(recent.frameId() > first + 1);
            }
            s.connection.pause().get(3, TimeUnit.SECONDS);
            Thread.sleep(40);
            try (var finalFrame = s.connection.acquireLatestFrame()) {
                /* Drain an asynchronous final publication. */
            }
            Thread.sleep(40);
            assertNull(s.connection.acquireLatestFrame());
            s.connection.resume().get(3, TimeUnit.SECONDS);
            try (var resumed = s.image()) {
                assertTrue(resumed.frameId() > first);
            }
            assertEquals(pid, s.process.pid());
            s.connection.stopAsync().get(5, TimeUnit.SECONDS);
            assertEquals(0, s.connection.completion().get(1, TimeUnit.SECONDS));
            assertFalse(s.process.isAlive());
            assertTrue(s.logs.stream().anyMatch(line -> line.contains("Runtime stopped")));
            var health =
                    s.structured.stream()
                            .map(RuntimeLogEntry::health)
                            .filter(Objects::nonNull)
                            .toList()
                            .getLast();
            assertEquals(LogHealth.Tail.COMPLETE, health.tail());
            assertEquals(health.finalWatermark(), health.admittedCursor());
            assertTrue(
                    s.structured.stream()
                            .map(RuntimeLogEntry::event)
                            .filter(Objects::nonNull)
                            .anyMatch(event ->
                                    event.nativeContext() != null
                                            && event.nativeContext()
                                                    .sessionId()
                                                    .equals("03".repeat(16))
                                            && !event.context()
                                                    .getOrDefault("runtimeVersion", "")
                                                    .isBlank()));
        }
    }

    public void pauseBeforeStartWaitsForExplicitResume() throws Exception {
        try (var s = new Native()) {
            s.connection.pause().get(3, TimeUnit.SECONDS);
            s.connection.startExecution().get(3, TimeUnit.SECONDS);
            Thread.sleep(80);
            assertNull(s.connection.acquireLatestFrame());
            s.connection.resume().get(3, TimeUnit.SECONDS);
            try (var image = s.image()) {
                assertEquals(640, image.width());
            }
            s.connection.stopAsync().get(5, TimeUnit.SECONDS);
        }
    }

    public void brokenVideoAndControlKillTheOwnedProcessAndKeepLogs() throws Exception {
        for (boolean video : new boolean[] {true, false})
            try (var s = new Native()) {
                s.connection.startExecution().get(3, TimeUnit.SECONDS);
                if (video) s.video.close();
                else s.control.close();
                assertThrows(
                        ExecutionException.class,
                        () -> s.connection.completion().get(4, TimeUnit.SECONDS));
                assertFalse(s.process.isAlive());
                assertTrue(s.logs.stream().anyMatch(line -> line.contains("connection failed")));
                assertTrue(
                        s.structured.stream()
                                .map(RuntimeLogEntry::health)
                                .filter(Objects::nonNull)
                                .anyMatch(health -> health.tail() == LogHealth.Tail.UNKNOWN_TAIL));
            }
    }
}
