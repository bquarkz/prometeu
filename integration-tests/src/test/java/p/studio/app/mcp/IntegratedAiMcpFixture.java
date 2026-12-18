package p.studio.app.mcp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.session.ProjectSession;
import p.studio.app.compiler.CompilerProjectKnowledge;
import p.studio.app.lsp.InProcessLanguageWorkspace;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.language.TaskLanguageQueries;
import p.studio.core.project.*;
import p.studio.core.session.*;

abstract class IntegratedAiMcpFixture {
    @TempDir Path root;
    final ObjectMapper json = new ObjectMapper();
    String credential, connection;
    LocalMcpServer server;
    HttpClient client;

    abstract AgentIntegrationPreparation preparation() throws Exception;

    abstract AgentConnection peer(Supplier<String> work, Executor executor);

    abstract AcpSettings settings();

    abstract long promptTimeoutSeconds();

    ObjectNode args() {
        return json.createObjectNode().put("projectRoot", root.toString());
    }

    HttpResponse<String> post(JsonNode body) throws Exception {
        var request =
                HttpRequest.newBuilder(server.connection().endpoint())
                        .timeout(Duration.ofSeconds(15))
                        .header("Authorization", "Bearer " + credential)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .header("MCP-Protocol-Version", "2025-06-18");
        if (connection != null) request.header("Mcp-Session-Id", connection);
        return client.send(
                request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    JsonNode call(String name, ObjectNode arguments) throws Exception {
        var request =
                json.createObjectNode()
                        .put("jsonrpc", "2.0")
                        .put("id", UUID.randomUUID().toString())
                        .put("method", "tools/call");
        request.putObject("params").put("name", name).set("arguments", arguments);
        var response = post(request);
        assertEquals(200, response.statusCode());
        var result = json.readTree(response.body()).path("result");
        assertFalse(result.path("isError").asBoolean(), result.toString());
        return result.path("structuredContent").path("value");
    }

    final void verifyIntegratedActivity() throws Exception {
        root = root.toRealPath();
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"app\",\"version\":\"1.0.0\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        var source = Files.createDirectories(root.resolve("src")).resolve("main.pbs");
        Files.writeString(source, "[Frame] fn frame() -> void {}\n");
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn frame() -> void;\n");
        String originalSource = Files.readString(source);
        var preparation = preparation();
        var setup = new ProjectLocalStudioSetupStore(json);
        var access = new ProjectAccessRegistry();
        var catalog = new ProjectCatalogService(root.getParent(), json, setup);
        var knowledge = new CompilerProjectKnowledge(access, catalog, json);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor();
                var language =
                        new InProcessLanguageWorkspace(null, null, catalog, knowledge, json)) {
            var taskTools =
                    new DefaultTaskTools(
                            access,
                            catalog,
                            (project, sink) -> {
                                throw new AssertionError("No build requested");
                            },
                            Optional.empty());
            var handlers = new HashMap<String, Function<JsonNode, McpToolResult>>();
            handlers.putAll(McpTaskTools.handlers(taskTools, json, false));
            handlers.putAll(McpProjectKnowledgeTools.handlers(knowledge, json));
            handlers.putAll(
                    McpLanguageTools.handlers(
                            new TaskLanguageQueries(access, language.savedQueries()), json));
            var calls = new ConcurrentHashMap<String, AtomicInteger>();
            handlers.replaceAll((name, handler) ->
                    arguments -> {
                        calls.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet();
                        return handler.apply(arguments);
                    });
            try (var http =
                            new LocalMcpServer(
                                    json,
                                    new McpToolRegistry(new McpToolCatalog(json), json, handlers));
                    var httpClient = HttpClient.newHttpClient()) {
                server = http;
                client = httpClient;
                server.start();
                try (var factory =
                        new DefaultProjectSessionFactory(
                                new ProjectLocalStudioStateStore(json),
                                setup,
                                language,
                                access,
                                new ExecutorOperationExecutor(workers),
                                new ProjectConnectionPublisher(server, json),
                                preparation)) {
                    ProjectSession session = factory.openForPlay(catalog.openProject(root));
                    assertTrue(session.automation().snapshot().manualAllowed());
                    assertNull(session.automation().snapshot().task());
                    credential =
                            json.readTree(
                                            Files.readString(
                                                    root.resolve(ProjectConnectionFiles.RELATIVE)))
                                    .path("credential")
                                    .asText();
                    var initialize =
                            json.createObjectNode()
                                    .put("jsonrpc", "2.0")
                                    .put("id", 1)
                                    .put("method", "initialize");
                    var params =
                            initialize.putObject("params").put("protocolVersion", "2025-06-18");
                    params.putObject("capabilities");
                    params.putObject("clientInfo")
                            .put("name", "controlled-work-peer")
                            .put("version", "1");
                    var initialized = post(initialize);
                    assertEquals(200, initialized.statusCode());
                    connection = initialized.headers().firstValue("Mcp-Session-Id").orElseThrow();
                    assertEquals(
                            202,
                            post(json.createObjectNode()
                                            .put("jsonrpc", "2.0")
                                            .put("method", "notifications/initialized"))
                                    .statusCode());
                    assertEquals(
                            "app",
                            call("studio_project_context", args()).path("projectName").asText());
                    var events = new CopyOnWriteArrayList<AgentConnection.Event>();
                    calls.clear();
                    AgentConnection peer =
                            peer(
                                    () -> {
                                        try {
                                            assertThrows(
                                                    ControlDeniedException.class,
                                                    () -> access.enterManual(root));
                                            call("studio_project_context", args());
                                            assertFalse(
                                                    call(
                                                                    "studio_reference_read",
                                                                    args().put(
                                                                                    "referenceId",
                                                                                    "pbs:quickstart"))
                                                            .path("text")
                                                            .asText()
                                                            .isBlank());
                                            String task =
                                                    call("studio_control_acquire", args())
                                                            .path("taskId")
                                                            .asText();
                                            assertFalse(task.isBlank());
                                            var query =
                                                    args().put("taskId", task)
                                                            .put("operation", "diagnostics");
                                            query.putObject("parameters")
                                                    .put("uri", source.toUri().toString());
                                            assertEquals(
                                                    "passed",
                                                    call("studio_language_query", query)
                                                            .path("analysis")
                                                            .path("summary")
                                                            .path("validationStatus")
                                                            .asText());
                                            call(
                                                    "studio_control_release",
                                                    args().put("taskId", task));
                                            assertFalse(
                                                    session.automation()
                                                            .snapshot()
                                                            .manualAllowed());
                                            return "end_turn";
                                        } catch (Exception failure) {
                                            throw new CompletionException(failure);
                                        }
                                    },
                                    workers);
                    var agent =
                            new ProjectAgentConnection(
                                    peer,
                                    session.automation(),
                                    () -> preparation.status(root),
                                    workers);
                    agent.events(events::add);
                    agent.connect(settings()).toCompletableFuture().join();
                    assertEquals(
                            AgentConnection.State.READY,
                            agent.status().state(),
                            "Existing authentication must be available; never start login automatically");
                    String sessionId =
                            agent.newSession().toCompletableFuture().get(40, TimeUnit.SECONDS);
                    assertEquals(
                            "end_turn",
                            agent.prompt(
                                            sessionId,
                                            "Qualification in this disposable project. Use only the Prometeu Studio MCP tools: "
                                                    + "read studio_project_context and pbs:quickstart through studio_reference_read, call studio_control_acquire, "
                                                    + "then studio_language_query diagnostics for src/main.pbs. Use projectRoot "
                                                    + root
                                                    + ". Report validation status. "
                                                    + "Do not edit files, execute commands, launch login, run builds or runtime. Release the task when finished.")
                                    .completion()
                                    .toCompletableFuture()
                                    .get(promptTimeoutSeconds(), TimeUnit.SECONDS));
                    for (String name :
                            List.of(
                                    "studio_project_context",
                                    "studio_reference_read",
                                    "studio_control_acquire",
                                    "studio_language_query"))
                        assertTrue(
                                calls.getOrDefault(name, new AtomicInteger()).get() > 0,
                                "Missing actual tool call: " + name);
                    assertTrue(
                            events.stream()
                                    .anyMatch(e ->
                                            e.kind() == AgentConnection.Kind.TEXT
                                                    && !e.text().isBlank()));
                    assertEquals(originalSource, Files.readString(source));
                    assertTrue(session.automation().snapshot().manualAllowed());
                    assertFalse(agent.busy());
                    assertTrue(Files.exists(root.resolve(ProjectConnectionFiles.RELATIVE)));
                    assertEquals(
                            "app",
                            call("studio_project_context", args()).path("projectName").asText());
                    agent.closeAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
                    session.close();
                    assertFalse(Files.exists(root.resolve(ProjectConnectionFiles.RELATIVE)));
                    assertFalse(Files.exists(root.resolve(".studio/lsp.json")));
                    assertEquals(401, post(initialize).statusCode());
                }
            }
        }
    }
}
