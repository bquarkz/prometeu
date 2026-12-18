package p.studio.app.mcp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.*;
import p.studio.api.operation.*;
import p.studio.api.shipper.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.core.runtime.HeadlessGateway;
import p.studio.core.session.*;
import p.studio.core.shipper.SavedProjectPreparation;

abstract class McpTaskFixture {
    String httpAuthorization;
    @TempDir Path root;
    final ObjectMapper mapper = new ObjectMapper();
    final ExecutorService workers = Executors.newCachedThreadPool();
    final ProjectAccessRegistry access = new ProjectAccessRegistry();
    final AtomicInteger builds = new AtomicInteger();
    final CountDownLatch buildEntered = new CountDownLatch(1), buildGate = new CountDownLatch(1);
    volatile boolean holdBuild, failBuild, infrastructureFailure;
    DefaultAutomationSession session;
    DefaultTaskTools service;
    ProjectCatalogService catalog;
    McpToolRegistry tools;
    FakeRuntime runtime;
    String task;

    @BeforeEach
    void setup() throws Exception {
        root = root.toRealPath();
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"game\",\"version\":\"1.0.0\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        catalog =
                new ProjectCatalogService(
                        root.getParent(), mapper, new ProjectLocalStudioSetupStore(mapper));
        session = new DefaultAutomationSession(root, new ExecutorOperationExecutor(workers));
        access.register(root, session::enterManual, () -> !session.snapshot().closed(), session);
        compose((project, sink) -> {
            builds.incrementAndGet();
            buildEntered.countDown();
            if (holdBuild) awaitGate(buildGate);
            if (infrastructureFailure) throw new IllegalStateException("test failure");
            return failBuild
                    ? ShipperPrepareResult.failed(List.of(), List.of("compile error"))
                    : new ShipperPrepareResult(
                            ShipperPreparationStatus.SUCCESS,
                            List.of(),
                            root.resolve("build/manifest.json"),
                            List.of(),
                            List.of());
        });
    }

    void compose(SavedProjectPreparation preparation) {
        service =
                new DefaultTaskTools(
                        access,
                        catalog,
                        preparation,
                        Optional.of((project, buildId, build) -> {
                            runtime = new FakeRuntime(buildId);
                            return runtime;
                        }));
        tools =
                new McpToolRegistry(
                        new McpToolCatalog(mapper),
                        mapper,
                        McpTaskTools.handlers(service, mapper, true));
    }

    @AfterEach
    void close() throws Exception {
        buildGate.countDown();
        if (runtime != null) {
            runtime.gate.countDown();
            runtime.shutdownGate.complete(null);
        }
        session.closeAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
        workers.shutdownNow();
    }

    ObjectNode args() {
        var args = mapper.createObjectNode().put("projectRoot", root.toString());
        if (task != null) args.put("taskId", task);
        return args;
    }

    ObjectNode rootOnly() {
        return mapper.createObjectNode().put("projectRoot", root.toString());
    }

    JsonNode call(String name, ObjectNode args) {
        return tools.call(name, args).wire();
    }

    JsonNode value(JsonNode response) {
        assertFalse(response.path("isError").asBoolean(), response.toString());
        return response.path("structuredContent").path("value");
    }

    void error(String code, JsonNode response) {
        assertEquals(
                code,
                response.path("structuredContent").path("error").path("code").asText(),
                response.toString());
    }

    JsonNode poll(String request) {
        return value(call("studio_operation_get", args().put("clientRequestId", request)));
    }

    JsonNode completed(String request) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        JsonNode result;
        do {
            result = poll(request);
            if (result.path("workerTerminated").asBoolean()) return result;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        fail("Operation did not finish: " + result);
        return null;
    }

    String connect(HttpClient client, LocalMcpServer server) throws Exception {
        var initialize =
                mapper.createObjectNode()
                        .put("jsonrpc", "2.0")
                        .put("id", 1)
                        .put("method", "initialize");
        var params = initialize.putObject("params").put("protocolVersion", "2025-06-18");
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "conformance-test").put("version", "1");
        String connection =
                post(client, server, null, initialize)
                        .headers()
                        .firstValue("Mcp-Session-Id")
                        .orElseThrow();
        assertEquals(
                202,
                post(
                                client,
                                server,
                                connection,
                                mapper.createObjectNode()
                                        .put("jsonrpc", "2.0")
                                        .put("method", "notifications/initialized"))
                        .statusCode());
        return connection;
    }

    JsonNode httpCompleted(
            HttpClient client, LocalMcpServer server, String connection, String request)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            var result =
                    value(
                            httpCall(
                                    client,
                                    server,
                                    connection,
                                    "studio_operation_get",
                                    args().put("clientRequestId", request)));
            if (result.path("workerTerminated").asBoolean()) return result;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Operation did not terminate");
    }

    JsonNode httpCall(
            HttpClient client,
            LocalMcpServer server,
            String connection,
            String name,
            ObjectNode arguments)
            throws Exception {
        var request =
                mapper.createObjectNode()
                        .put("jsonrpc", "2.0")
                        .put("id", UUID.randomUUID().toString())
                        .put("method", "tools/call");
        request.putObject("params").put("name", name).set("arguments", arguments);
        var response = post(client, server, connection, request);
        assertEquals(200, response.statusCode(), response.body());
        var body = mapper.readTree(response.body());
        assertFalse(body.has("error"), body.toString());
        return body.path("result");
    }

    HttpResponse<String> post(
            HttpClient client, LocalMcpServer server, String connection, JsonNode body)
            throws Exception {
        var request =
                HttpRequest.newBuilder(server.connection().endpoint())
                        .timeout(Duration.ofSeconds(10))
                        .header("Authorization", httpAuthorization)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .header("MCP-Protocol-Version", "2025-06-18");
        if (connection != null) request.header("Mcp-Session-Id", connection);
        return client.send(
                request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static void awaitGate(CountDownLatch gate) {
        boolean interrupted = false;
        while (true) {
            try {
                gate.await();
                break;
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    final class FakeRuntime implements HeadlessGateway.Session {
        final String id = UUID.randomUUID().toString(), build;
        final AtomicInteger advances = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1), gate = new CountDownLatch(1);
        final CountDownLatch shutdownEntered = new CountDownLatch(1);
        CompletableFuture<Void> shutdownGate = CompletableFuture.completedFuture(null);
        TaskTools.HeadlessAction lastAction;
        volatile boolean stopped, hold, cancelled;
        boolean refuseShutdown;
        Map<String, Object> stopPolicy;
        volatile AutomationOutcome.Kind kind = AutomationOutcome.Kind.SUCCEEDED;
        Map<String, Object> input;

        FakeRuntime(String build) {
            this.build = build;
        }

        public String sessionId() {
            return id;
        }

        public void cancel() {
            cancelled = true;
        }

        public CompletionStage<Void> shutdown() {
            shutdownEntered.countDown();
            return shutdownGate.thenRun(() -> stopped = true);
        }

        public CompletionStage<TaskTools.HeadlessReply> stop(Map<String, Object> policy) {
            stopPolicy = policy;
            if (refuseShutdown && !Boolean.TRUE.equals(policy.get("discardUnsaved")))
                return CompletableFuture.failedFuture(
                        new AutomationException(
                                new AutomationFailure(
                                        AutomationFailure.Code.MEMCARD_ERROR,
                                        "Unsaved changes",
                                        Map.of(
                                                "code",
                                                "memcard_error",
                                                "details",
                                                Map.of("reason", "unsaved_changes")))));
            return shutdown()
                    .thenApply(v -> new TaskTools.HeadlessReply(Map.of("sessionId", id), null));
        }

        public long maxFramesPerAdvance() {
            return 600;
        }

        CanonicalCapture capture(long logical) {
            return new CanonicalCapture(
                    id,
                    build,
                    logical,
                    900,
                    1,
                    1,
                    1,
                    Base64.getDecoder()
                            .decode(
                                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aK1kAAAAASUVORK5CYII="));
        }

        public TaskTools.HeadlessReply call(
                TaskTools.HeadlessAction action, Map<String, Object> input) {
            this.input = input;
            lastAction = action;
            return new TaskTools.HeadlessReply(
                    Map.of("sessionId", id),
                    action == TaskTools.HeadlessAction.CAPTURE ? capture(5) : null);
        }

        public AutomationOutcome advance(
                long frames, Consumer<TrackedOperation.Progress> progress) {
            advances.incrementAndGet();
            progress.accept(new TrackedOperation.Progress(frames, Math.min(2, frames)));
            entered.countDown();
            if (hold) awaitGate(gate);
            long completed = cancelled ? Math.min(2, frames) : frames;
            return new AutomationOutcome(
                    cancelled ? AutomationOutcome.Kind.CANCELLED : kind,
                    frames,
                    completed,
                    List.of(),
                    capture(completed));
        }
    }
}
