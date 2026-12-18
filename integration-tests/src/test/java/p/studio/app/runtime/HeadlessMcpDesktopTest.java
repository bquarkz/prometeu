package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import p.studio.AppMode;
import p.studio.api.automation.*;
import p.studio.api.execution.ExecutionState;
import p.studio.api.operation.OperationExecutor;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.api.shipper.Shipper;
import p.studio.app.StudioApplicationConfiguration;
import p.studio.app.mcp.LocalMcpServer;
import p.studio.app.mcp.McpToolCatalog;
import p.studio.app.mcp.ProjectConnectionFiles;
import p.studio.app.runtime.studio.StudioRuntimeGateway;
import p.studio.compiler.FrontendRegistryService;
import p.studio.core.execution.DefaultExecutionControllerFactory;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectLocalStudioSetupStore;

/** Full real loop: external HTTP client -> app -> Rust JSONL and shared automation state. */
@Tag("integration")
class HeadlessMcpDesktopTest {
    @TempDir Path root;
    final ObjectMapper mapper = new ObjectMapper();
    final Set<ProcessHandle> owned = new HashSet<>();
    ConfigurableApplicationContext app;
    ProjectSession project;
    LocalMcpServer server;
    HttpClient client;
    String connection, task, build, session;
    String authorization = "Bearer unavailable";
    Path installation, source;

    @BeforeEach
    void open() throws Exception {
        String configured = System.getProperty("studio.test.runtimeInstall", "");
        assertFalse(configured.isBlank(), "Supply -PstudioRuntimeInstall=<runtime distribution>");
        installation = Path.of(configured).toRealPath();
        root = root.toRealPath();
        app =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(false)
                        .run();
        for (var ref :
                FrontendRegistryService.require("pbs")
                        .documentation()
                        .orElseThrow()
                        .references(1, AppMode.Game)) {
            if (!ref.id().startsWith("pbs:example:game:1:")) continue;
            Path file = root.resolve(ref.id().substring("pbs:example:game:1:".length()));
            Files.createDirectories(file.getParent());
            Files.writeString(file, ref.text());
        }
        source = root.resolve("src/main.pbs");
        var reference = app.getBean(ProjectCatalog.class).openProject(root);
        app.getBean(ProjectLocalStudioSetupStore.class)
                .save(reference, new ProjectLocalStudioSetup(installation.toString(), null));
        project = app.getBean(ProjectSessionFactory.class).open(reference);
        server = app.getBean(LocalMcpServer.class);
        client = HttpClient.newHttpClient();
    }

    void connect() throws Exception {
        authorization = "Bearer " + ProjectConnectionFiles.read(root, mapper).credential();
        connection = null;
        var initialize = request("initialize");
        var params = initialize.putObject("params").put("protocolVersion", "2025-06-18");
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "real-loop-test").put("version", "1");
        var response = post(initialize);
        assertEquals(200, response.statusCode());
        connection = response.headers().firstValue("Mcp-Session-Id").orElseThrow();
        assertEquals(
                202,
                post(mapper.createObjectNode()
                                .put("jsonrpc", "2.0")
                                .put("method", "notifications/initialized"))
                        .statusCode());
    }

    @AfterEach
    void close() throws Exception {
        try {
            if (project != null) project.close();
        } finally {
            if (client != null) client.close();
            if (app != null) app.close();
        }
        assertTrue(
                owned.stream().noneMatch(ProcessHandle::isAlive),
                "No managed runtime may survive the test");
    }

    void grant() throws Exception {
        assertTrue(
                project.automation()
                        .grant(false)
                        .toCompletableFuture()
                        .get(10, TimeUnit.SECONDS)
                        .success());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (project.automation().snapshot().state() != ControlState.WAITING_FOR_AGENT
                && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(ControlState.WAITING_FOR_AGENT, project.automation().snapshot().state());
        connect();
    }

    void acquire() throws Exception {
        grant();
        task = value(call("studio_control_acquire", args())).path("taskId").asText();
    }

    void prepareLongRun() throws Exception {
        // Real guest work below the watchdog budget makes a 600-frame call observable in flight.
        Files.writeString(
                source,
                Files.readString(source)
                        .replace(
                                "fn frame() -> void {",
                                "fn frame() -> void { let spin: int = 0; while (spin < 10000) { spin = spin + 1; }"));
        acquire();
        build("long-build");
        boot();
    }

    JsonNode startRunning(String requestId) throws Exception {
        var receipt =
                value(
                        call(
                                "studio_headless_advance",
                                args().put("clientRequestId", requestId).put("frames", 600)));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            var status =
                    value(call("studio_operation_get", args().put("clientRequestId", requestId)));
            assertFalse(status.path("workerTerminated").asBoolean(), status.toString());
            if (status.path("progress").path("completedFrames").asInt() > 0) return receipt;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("No runtime progress");
    }

    @Test
    void disconnectAndDuplicateReceiptDoNotReplayAndCancellationRetainsTask() throws Exception {
        prepareLongRun();
        var receipt = startRunning("cancel-me");
        var delete =
                HttpRequest.newBuilder(server.connection().endpoint())
                        .DELETE()
                        .header("Authorization", authorization)
                        .header("Mcp-Session-Id", connection)
                        .build();
        assertEquals(200, client.send(delete, HttpResponse.BodyHandlers.discarding()).statusCode());
        client.close();
        client = HttpClient.newHttpClient();
        connect();
        assertEquals(ControlState.AGENT_WORKING, project.automation().snapshot().state());
        assertEquals(
                receipt.path("operationId"),
                value(
                                call(
                                        "studio_headless_advance",
                                        args().put("clientRequestId", "cancel-me")
                                                .put("frames", 600)))
                        .path("operationId"));
        value(
                call(
                        "studio_operation_cancel",
                        args().put("operationId", receipt.path("operationId").asText())));
        var result = value(completed("cancel-me"));
        assertEquals("CANCELLED", result.path("result").path("status").asText(), result.toString());
        assertTrue(result.path("progress").path("completedFrames").asInt() < 600);
        assertEquals(ControlState.AGENT_WORKING, project.automation().snapshot().state());
        assertEquals(
                session, value(call("studio_headless_state", args())).path("sessionId").asText());
        assertArrayEquals(
                png(call("studio_operation_get", args().put("clientRequestId", "cancel-me"))),
                project.automation().snapshot().capture().png());
    }

    @Test
    void sharedObservationAndHttpDistinguishHistoricalAdvanceCurrentResetAndReturnedControl()
            throws Exception {
        acquire();
        build("observation-build");
        boot();
        value(
                call(
                        "studio_headless_advance",
                        args().put("clientRequestId", "observed").put("frames", 3)));
        var finished = value(completed("observed"));
        assertEquals(
                3, finished.path("observation").path("progress").path("completedFrames").asInt());
        assertEquals(
                "observed",
                finished.path("observation").path("context").path("clientRequestId").asText());
        var reset = value(call("studio_headless_reset", args()));
        assertEquals("UNBOOTED", reset.path("observation").path("lifecycle").asText());
        var queried =
                value(call("studio_operation_get", args().put("clientRequestId", "observed")));
        assertEquals(finished.path("observation"), queried.path("observation"));
        assertEquals("UNBOOTED", queried.path("currentObservation").path("lifecycle").asText());
        var context =
                value(
                        call(
                                "studio_project_context",
                                mapper.createObjectNode().put("projectRoot", root.toString())));
        assertEquals("AGENT_WORKING", context.path("control").path("state").asText());
        assertEquals("UNBOOTED", context.path("runtime").path("lifecycle").asText());
        var released = value(call("studio_control_release", args()));
        assertEquals("MANUAL", released.path("control").path("state").asText());
        assertEquals("COMPLETED", released.path("control").path("cleanup").asText());
        assertTrue(released.path("control").path("taskRevoked").asBoolean());
    }

    @Test
    void revokeWaitsForRuntimeAndDocumentRefreshAndRejectsLateCalls() throws Exception {
        prepareLongRun();
        value(
                call(
                        "studio_headless_advance",
                        args().put("clientRequestId", "before-revoke").put("frames", 1)));
        completed("before-revoke");
        var lastCapture = project.automation().snapshot().capture();
        var refreshEntered = new CompletableFuture<Void>();
        var refreshGate = new CompletableFuture<Void>();
        var refreshed = new AtomicReference<String>();
        var handoff =
                project.automation()
                        .registerDocuments(
                                new DocumentHandoff() {
                                    public CompletionStage<Boolean> hasUnsavedChanges() {
                                        return CompletableFuture.completedFuture(false);
                                    }

                                    public CompletionStage<Void> saveAll() {
                                        throw new AssertionError("Do not write old buffers");
                                    }

                                    public CompletionStage<Void> refreshFromDisk() {
                                        assertTrue(
                                                owned.stream().noneMatch(ProcessHandle::isAlive),
                                                "Runtime must stop before refresh");
                                        refreshEntered.complete(null);
                                        return refreshGate.thenRun(() -> {
                                            try {
                                                refreshed.set(Files.readString(source));
                                            } catch (Exception failure) {
                                                throw new RuntimeException(failure);
                                            }
                                        });
                                    }
                                });
        try {
            String edited = Files.readString(source) + "\n// external edit retained on revoke\n";
            Files.writeString(source, edited);
            startRunning("revoked");
            var reclaim = project.automation().reclaim().toCompletableFuture();
            try {
                refreshEntered.get(10, TimeUnit.SECONDS);
            } catch (TimeoutException failure) {
                throw new AssertionError(
                        "Return did not reach document refresh: "
                                + project.automation().snapshot().controlObservation()
                                + "; runtime="
                                + project.automation().snapshot().runtimeObservation(),
                        failure);
            }
            assertEquals(ControlState.RETURNING_CONTROL, project.automation().snapshot().state());
            assertFalse(project.automation().snapshot().manualAllowed());
            assertEquals(200, post(request("ping")).statusCode());
            assertError(
                    "INVALID_TASK",
                    call("studio_operation_get", args().put("clientRequestId", "revoked")));
            assertSame(
                    lastCapture,
                    project.automation().snapshot().capture(),
                    "Revoked work must not publish a late frame");
            refreshGate.complete(null);
            assertTrue(reclaim.get(10, TimeUnit.SECONDS).success());
            assertEquals(ControlState.MANUAL, project.automation().snapshot().state());
            assertEquals(edited, refreshed.get());
            assertEquals(edited, Files.readString(source));
            assertStale(true);
        } finally {
            refreshGate.complete(null);
            handoff.close();
        }
    }

    @Test
    void waitingRevokeProjectCloseAndReopenNeverRestoreAuthority() throws Exception {
        grant();
        assertTrue(
                project.automation()
                        .reclaim()
                        .toCompletableFuture()
                        .get(10, TimeUnit.SECONDS)
                        .success());
        assertEquals(ControlState.MANUAL, project.automation().snapshot().state());
        assertEquals(200, post(request("ping")).statusCode());
        assertError("NOT_GRANTED", call("studio_control_acquire", args()));
        prepareLongRun();
        startRunning("close-project");
        project.close();
        assertTrue(owned.stream().noneMatch(ProcessHandle::isAlive));
        assertEquals(401, post(request("ping")).statusCode());
        project = app.getBean(ProjectSessionFactory.class).open(project.projectReference());
        assertEquals(ControlState.MANUAL, project.automation().snapshot().state());
        assertEquals(401, post(request("ping")).statusCode());
    }

    @Test
    void applicationContextShutdownClosesActiveProjectAndRuntime() throws Exception {
        prepareLongRun();
        startRunning("close-app");
        app.close();
        assertTrue(project.automation().snapshot().closed());
        assertTrue(owned.stream().noneMatch(ProcessHandle::isAlive));
        assertFalse(server.isRunning());
    }

    @Test
    void nonresponsiveOwnedHostIsKilledAndHumanCanRetryReclaim() throws Exception {
        prepareLongRun();
        startRunning("frozen");
        var child =
                owned.stream()
                        .filter(p -> p.info().command().orElse("").endsWith("prometeu-headless"))
                        .findFirst()
                        .orElseThrow();
        // POSIX desktop gate: freeze only this test's observed child, never a discovered user
        // process.
        assertEquals(
                0,
                new ProcessBuilder("/bin/kill", "-STOP", Long.toString(child.pid()))
                        .start()
                        .waitFor());
        var outcome =
                project.automation().reclaim().toCompletableFuture().get(12, TimeUnit.SECONDS);
        assertEquals(ControlResult.Status.CLEANUP_FAILED, outcome.status());
        assertFalse(project.automation().snapshot().manualAllowed());
        assertTrue(owned.stream().noneMatch(ProcessHandle::isAlive));
        assertTrue(
                project.automation()
                        .reclaim()
                        .toCompletableFuture()
                        .get(5, TimeUnit.SECONDS)
                        .success());
        assertTrue(project.automation().snapshot().manualAllowed());
    }

    @Test
    void realManualDebugStillRunsAfterAgentReleaseAndBlocksNewGrant() throws Exception {
        acquire();
        build("before-debug");
        boot();
        value(call("studio_control_release", args()));
        // Match the interactive factory used by the current Studio frontend.
        var interactive =
                new DefaultExecutionControllerFactory(
                        app.getBean(Shipper.class),
                        new StudioRuntimeGateway(
                                app.getBean(com.fasterxml.jackson.databind.ObjectMapper.class)),
                        app.getBean(OperationExecutor.class),
                        app.getBean(ProjectAccessRegistry.class));
        try (var debug =
                interactive.create(
                        project.projectReference(),
                        project.projectLocalStudioSetup(),
                        project.executionSession())) {
            var running = debug.play().completion().toCompletableFuture().get(15, TimeUnit.SECONDS);
            assertEquals(ExecutionState.RUNNING, running.state(), running.toString());
            ProcessHandle.current()
                    .descendants()
                    .filter(p -> p.info().command().orElse("").startsWith(installation + "/"))
                    .forEach(owned::add);
            assertEquals(
                    ControlResult.Status.BUSY,
                    project.automation()
                            .grant(false)
                            .toCompletableFuture()
                            .get(2, TimeUnit.SECONDS)
                            .status());
            debug.stopAsync().toCompletableFuture().get(10, TimeUnit.SECONDS);
            assertEquals(ExecutionState.STOPPED, project.executionSession().snapshot().state());
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
        while ((!project.automation().snapshot().canGrant()
                        || owned.stream().anyMatch(ProcessHandle::isAlive))
                && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(owned.stream().noneMatch(ProcessHandle::isAlive));
        assertTrue(
                project.automation()
                        .grant(false)
                        .toCompletableFuture()
                        .get(3, TimeUnit.SECONDS)
                        .success());
        assertTrue(
                project.automation()
                        .reclaim()
                        .toCompletableFuture()
                        .get(3, TimeUnit.SECONDS)
                        .success());
    }

    @Test
    void forcedHostLossPreservesKnownProgressAndRequiresExplicitNewSession() throws Exception {
        prepareLongRun();
        startRunning("crash");
        var child =
                owned.stream()
                        .filter(p -> p.info().command().orElse("").endsWith("prometeu-headless"))
                        .findFirst()
                        .orElseThrow();
        assertTrue(child.destroyForcibly());
        child.onExit().get(5, TimeUnit.SECONDS);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        JsonNode result;
        do {
            result = value(call("studio_operation_get", args().put("clientRequestId", "crash")));
            if (result.path("workerTerminated").asBoolean()) break;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        assertTrue(result.path("workerTerminated").asBoolean());
        assertEquals("INFRASTRUCTURE_FAILURE", result.path("failure").path("code").asText());
        assertTrue(result.path("progress").path("completedFrames").asInt() < 600);
        assertEquals(ControlState.AGENT_WORKING, project.automation().snapshot().state());
        assertEquals(
                result.path("operationId"),
                value(
                                call(
                                        "studio_headless_advance",
                                        args().put("clientRequestId", "crash").put("frames", 600)))
                        .path("operationId"));
        value(call("studio_headless_shutdown", args()));
        String previous = session;
        boot();
        assertNotEquals(previous, session);
        value(
                call(
                        "studio_headless_advance",
                        args().put("clientRequestId", "after-crash").put("frames", 1)));
        assertEquals(
                "SUCCEEDED",
                value(completed("after-crash")).path("result").path("status").asText());
    }

    @Test
    void compileErrorAndGuestFaultCanBeCorrectedThroughHttpWithinTheSameTask() throws Exception {
        acquire();
        String identity = task;
        String original = Files.readString(source);
        build("good");
        boot();
        Files.writeString(source, "fn frame( {");
        var query = args().put("operation", "diagnostics");
        query.putObject("parameters").put("uri", source.toUri().toString());
        assertFalse(value(call("studio_language_query", query)).path("result").isEmpty());
        value(call("studio_build_start", args().put("clientRequestId", "invalid")));
        var failed = value(completed("invalid")).path("result");
        assertEquals("FAILED", failed.path("status").asText());
        assertFalse(failed.path("diagnostics").isEmpty());
        assertEquals(identity, project.automation().snapshot().task().value());
        Files.writeString(source, original.replace("x = x + 1;", "x = x / (x - x);"));
        build("guest-fault");
        boot();
        value(
                call(
                        "studio_headless_advance",
                        args().put("clientRequestId", "faulted").put("frames", 3)));
        var fault = value(completed("faulted")).path("result");
        assertEquals("GUEST_FAULT", fault.path("status").asText());
        assertFalse(fault.path("diagnostics").isEmpty());
        assertFalse(value(call("studio_headless_fault", args())).path("fault").isNull());
        assertEquals(identity, project.automation().snapshot().task().value());
        Files.writeString(source, original);
        assertTrue(value(call("studio_language_query", query)).path("result").isEmpty());
        build("corrected");
        boot();
        value(
                call(
                        "studio_headless_advance",
                        args().put("clientRequestId", "corrected-run").put("frames", 3)));
        assertEquals(
                "SUCCEEDED",
                value(completed("corrected-run")).path("result").path("status").asText());
        assertEquals(identity, project.automation().snapshot().task().value());
        value(call("studio_control_release", args()));
        assertTrue(project.automation().snapshot().manualAllowed());
    }

    @Test
    void fullHttpLoopMatchesRawRuntimePixelsAndSharedCaptureAcrossResetAndRebuild()
            throws Exception {
        assertEquals(401, post(request("ping")).statusCode());
        grant();
        var advertised =
                mapper.readTree(post(request("tools/list")).body()).path("result").path("tools");
        var names = new HashSet<String>();
        advertised.forEach(
                tool -> assertTrue(names.add(tool.path("name").asText()), "Duplicate tool"));
        assertEquals(new McpToolCatalog(mapper).names(), names);
        assertTrue(
                value(call("studio_project_context", args()))
                        .path("languages")
                        .toString()
                        .contains("pbs"));
        value(
                call(
                        "studio_reference_read",
                        args().put("referenceId", "pbs:quickstart").put("limit", 100)));
        var sdk =
                value(
                        call(
                                "studio_reference_read",
                                args().put("referenceId", "pbs:sdk:game:1:sdk/input/main.pbs")
                                        .put("limit", 1000)));
        assertTrue(
                sdk.toString().contains("LowPad"),
                "Consult installed SDK source through the indexed read-only reference");
        assertEquals(ControlState.WAITING_FOR_AGENT, project.automation().snapshot().state());
        task = value(call("studio_control_acquire", args())).path("taskId").asText();
        assertFalse(task.isBlank());
        // Agent-native edit of the installed example; SDK remains unchanged.
        String edited =
                Files.readString(source)
                        .replace(
                                "import { Gfx } from @sdk:gfx;",
                                "import { Gfx } from @sdk:gfx;\nimport { Pad, Button, Touch } from @sdk:input;")
                        .replace(
                                "x = x + 1;",
                                "if (Pad.down(Button.Right)) { x = x + 3; } else { x = x + 1; }");
        Files.writeString(source, edited);
        var query = args().put("operation", "diagnostics");
        query.putObject("parameters").put("uri", source.toUri().toString());
        assertTrue(value(call("studio_language_query", query)).path("result").isEmpty());
        var symbols = args().put("operation", "documentSymbols");
        symbols.putObject("parameters").put("uri", source.toUri().toString());
        assertTrue(
                value(call("studio_language_query", symbols))
                        .path("result")
                        .toString()
                        .contains("frame"));
        int inputOffset = edited.indexOf("x = x + 3;") + "x = ".length();
        String preceding = edited.substring(0, inputOffset);
        var definition = args().put("operation", "definition");
        definition
                .putObject("parameters")
                .put("uri", source.toUri().toString())
                .putObject("position")
                .put("line", preceding.chars().filter(c -> c == '\n').count())
                .put("character", inputOffset - preceding.lastIndexOf('\n') - 1);
        var locations = value(call("studio_language_query", definition)).path("result");
        assertFalse(locations.isEmpty(), "Navigate the saved PBS source through the actual LSP");
        assertEquals(source.toUri().toString(), locations.get(0).path("uri").asText());
        build("first-build");
        boot();
        assertEquals(
                "NO_FRAME_AVAILABLE",
                call("studio_headless_capture", args())
                        .path("structuredContent")
                        .path("error")
                        .path("code")
                        .asText());

        List<JsonNode> first;
        try (var oracle = new DirectHeadlessOracle(installation, root.resolve("build"))) {
            first = timeline("first", oracle);
        }
        value(call("studio_headless_reset", args()));
        assertStale(true);
        String previousSession = session;
        boot();
        assertEquals(previousSession, session);
        try (var oracle = new DirectHeadlessOracle(installation, root.resolve("build"))) {
            assertSameTimeline(first, timeline("reset", oracle));
        }
        value(call("studio_headless_shutdown", args()));
        assertStale(true);
        boot();
        assertNotEquals(previousSession, session);
        try (var oracle = new DirectHeadlessOracle(installation, root.resolve("build"))) {
            assertSameTimeline(first, timeline("fresh", oracle));
        }

        String oldBuild = build;
        Files.writeString(source, edited.replace("Color.rgb(16, 20, 28)", "Color.rgb(80, 40, 20)"));
        assertTrue(value(call("studio_language_query", query)).path("result").isEmpty());
        build("rebuild");
        assertNotEquals(oldBuild, build);
        assertStale(true);
        var historical =
                value(call("studio_operation_get", args().put("clientRequestId", "fresh-0")));
        assertTrue(historical.path("capture").path("stale").asBoolean());
        boot();
        try (var oracle = new DirectHeadlessOracle(installation, root.resolve("build"))) {
            var rebuilt = timeline("rebuilt", oracle);
            assertFalse(Arrays.equals(png(first.getFirst()), png(rebuilt.getFirst())));
        }
        value(call("studio_control_release", args()));
        assertEquals(ControlState.MANUAL, project.automation().snapshot().state());
        assertStale(true);
        assertTrue(project.automation().snapshot().canGrant());
        assertTrue(Files.readString(source).contains("Color.rgb(80, 40, 20)"));
    }

    List<JsonNode> timeline(String prefix, DirectHeadlessOracle oracle) throws Exception {
        // RIGHT held for two frames, released for one, held for another three.
        int[] frames = {2, 1, 3};
        int[] logical = {2, 3, 6};
        int[] x = {3, 6, 13};
        var captures = new ArrayList<JsonNode>();
        for (int i = 0; i < frames.length; i++) {
            if (i == 1) {
                value(call("studio_headless_clear_input", args()));
                oracle.call("clear_input");
            } else {
                var input = mapper.createObjectNode().put("right", true);
                value(call("studio_headless_set_input", args().set("input", input)));
                oracle.call("set_input", input);
            }
            String requestId = prefix + "-" + i;
            var receipt =
                    value(
                            call(
                                    "studio_headless_advance",
                                    args().put("clientRequestId", requestId)
                                            .put("frames", frames[i])));
            var result = completed(requestId);
            assertEquals("SUCCEEDED", value(result).path("result").path("status").asText());
            assertEquals(frames[i], value(result).path("progress").path("completedFrames").asInt());
            // Retrying the same receipt must not execute another batch of frames.
            assertEquals(
                    receipt.path("operationId"),
                    value(
                                    call(
                                            "studio_headless_advance",
                                            args().put("clientRequestId", requestId)
                                                    .put("frames", frames[i])))
                            .path("operationId"));
            var advanced =
                    oracle.call("advance", mapper.createObjectNode().put("frames", frames[i]));
            assertEquals("completed", advanced.path("stop").asText());
            var raw = oracle.call("capture");
            var image = call("studio_headless_capture", args());
            assertArrayEquals(png(result), png(image));
            var imageMetadata = ((ObjectNode) value(image)).deepCopy();
            imageMetadata.remove("observation");
            assertEquals(value(result).path("capture"), imageMetadata);
            compareCapture(raw, image, logical[i], x[i]);
            captures.add(raw.deepCopy());
            var actualState = value(call("studio_headless_state", args())).path("state");
            assertEquals(oracle.call("get_state"), actualState);
            assertEquals(
                    oracle.call("get_fault"),
                    value(call("studio_headless_fault", args())).path("fault"));
        }
        return captures;
    }

    void compareCapture(JsonNode raw, JsonNode image, int logical, int rectangleX)
            throws Exception {
        var metadata = value(image);
        for (String field :
                List.of(
                        "logicalFrameIndex",
                        "frameId",
                        "width",
                        "height",
                        "stridePixels",
                        "pixelFormat",
                        "mimeType")) assertEquals(raw.path(field), metadata.path(field), field);
        assertEquals(logical, metadata.path("logicalFrameIndex").asInt());
        assertEquals(build, metadata.path("buildId").asText());
        assertEquals(session, metadata.path("sessionId").asText());
        byte[] expected = Base64.getDecoder().decode(raw.path("data").asText());
        assertArrayEquals(expected, png(image));
        final BufferedImage decoded;
        try (var encoded = new MemoryCacheImageInputStream(new ByteArrayInputStream(expected))) {
            var decoder = ImageIO.getImageReaders(encoded).next();
            try {
                decoder.setInput(encoded);
                decoded = decoder.read(0);
            } finally {
                decoder.dispose();
            }
        }
        int width = decoded.getWidth(), height = decoded.getHeight();
        assertEquals(metadata.path("width").asInt(), width);
        assertEquals(metadata.path("height").asInt(), height);
        assertEquals(
                0xfff0a030,
                decoded.getRGB(
                        rectangleX,
                        32)); // Actual input-sensitive rectangle, not only matching blank images.
        assertNotEquals(0xfff0a030, decoded.getRGB(rectangleX - 1, 32));
        var snapshot = project.automation().snapshot();
        assertArrayEquals(expected, snapshot.capture().png());
        assertEquals(metadata.path("frameId").bigIntegerValue(), snapshot.capture().frameId());
        assertStale(false);
    }

    void assertStale(boolean stale) throws Exception {
        assertEquals(stale, project.automation().snapshot().stale());
    }

    void assertSameTimeline(List<JsonNode> expected, List<JsonNode> actual) {
        assertEquals(
                expected,
                actual,
                "Raw runtime captures, pixels and both frame identities repeat exactly");
    }

    void build(String requestId) throws Exception {
        value(call("studio_build_start", args().put("clientRequestId", requestId)));
        var result = value(completed(requestId)).path("result");
        assertEquals("SUCCESS", result.path("status").asText(), result.toString());
        build = result.path("buildId").asText();
        assertFalse(build.isBlank());
    }

    void boot() throws Exception {
        session =
                value(call("studio_headless_boot", args().put("buildId", build)))
                        .path("sessionId")
                        .asText();
        assertFalse(session.isBlank());
        ProcessHandle.current()
                .descendants()
                .filter(p -> p.info().command().orElse("").startsWith(installation + "/"))
                .forEach(owned::add);
        assertFalse(
                owned.isEmpty(),
                "Observe the actual packaged runtime, not an in-process replacement");
    }

    JsonNode completed(String id) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        do {
            var reply = call("studio_operation_get", args().put("clientRequestId", id));
            var result = value(reply);
            if (result.path("workerTerminated").asBoolean()) {
                assertTrue(result.path("failure").isNull(), result.toString());
                return reply;
            }
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Operation did not finish: " + id);
    }

    ObjectNode args() {
        var args = mapper.createObjectNode().put("projectRoot", root.toString());
        if (task != null) args.put("taskId", task);
        return args;
    }

    ObjectNode request(String method) {
        return mapper.createObjectNode()
                .put("jsonrpc", "2.0")
                .put("id", UUID.randomUUID().toString())
                .put("method", method);
    }

    JsonNode call(String name, ObjectNode args) throws Exception {
        var request = request("tools/call");
        request.putObject("params").put("name", name).set("arguments", args);
        var response = post(request);
        assertEquals(200, response.statusCode());
        var body = mapper.readTree(response.body());
        assertFalse(body.has("error"), body.toString());
        return body.path("result");
    }

    HttpResponse<String> post(JsonNode body) throws Exception {
        var request =
                HttpRequest.newBuilder(server.connection().endpoint())
                        .timeout(Duration.ofSeconds(15))
                        .header("Authorization", authorization)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .header("MCP-Protocol-Version", "2025-06-18");
        if (connection != null) request.header("Mcp-Session-Id", connection);
        return client.send(
                request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    void assertError(String code, JsonNode result) {
        assertTrue(result.path("isError").asBoolean(), result.toString());
        assertEquals(
                code,
                result.path("structuredContent").path("error").path("code").asText(),
                result.toString());
    }

    JsonNode value(JsonNode result) {
        assertFalse(result.path("isError").asBoolean(), result.toString());
        return result.path("structuredContent").path("value");
    }

    byte[] png(JsonNode result) {
        if (result.has("data")) return Base64.getDecoder().decode(result.path("data").asText());
        assertEquals("image", result.path("content").get(1).path("type").asText());
        assertEquals("image/png", result.path("content").get(1).path("mimeType").asText());
        return Base64.getDecoder().decode(result.path("content").get(1).path("data").asText());
    }
}
