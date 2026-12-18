package p.studio.app.lsp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.studio.api.automation.*;
import p.studio.api.session.ProjectSession;
import p.studio.app.compiler.CompilerProjectKnowledge;
import p.studio.app.mcp.LocalMcpServer;
import p.studio.app.mcp.McpLanguageTools;
import p.studio.app.mcp.McpProjectKnowledgeTools;
import p.studio.app.mcp.McpToolCatalog;
import p.studio.app.mcp.McpToolRegistry;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.language.LanguageQueryPort;
import p.studio.core.language.TaskLanguageQueries;
import p.studio.core.project.*;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.lsp.messages.LspProjectContext;

@Tag("integration")
class AutomationLspQueriesTest {
    String httpAuthorization;
    @TempDir Path temporary;
    final ObjectMapper mapper = new ObjectMapper();
    final ExecutorService workers = Executors.newCachedThreadPool();
    InProcessLanguageWorkspace language;
    ProjectSession session;
    TaskLanguageQueries queries;
    ProjectKnowledge knowledge;
    final ProjectAccessRegistry access = new ProjectAccessRegistry();
    Path root, source;
    String task;
    static final String CODE =
            "fn helper() -> int { return 1; }\nfn main() -> int { return helper(); }\n";

    @BeforeEach
    void open() throws Exception {
        root = Files.createDirectory(temporary.resolve("app")).toRealPath();
        source = Files.createDirectories(root.resolve("src")).resolve("main.pbs");
        manifest(root, "app", List.of());
        Files.writeString(source, CODE);
        Files.writeString(
                source.resolveSibling("mod.barrel"),
                "pub fn helper() -> int;\npub fn main() -> int;\n");
        var setup = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary, mapper, setup);
        knowledge = new CompilerProjectKnowledge(access, catalog, mapper);
        language = new InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
        session =
                new DefaultProjectSessionFactory(
                                new ProjectLocalStudioStateStore(mapper),
                                setup,
                                language,
                                access,
                                new ExecutorOperationExecutor(workers))
                        .open(catalog.openProject(root));
        queries = new TaskLanguageQueries(access, language.savedQueries());
    }

    void closeLanguageAndAssertUnavailable(LspProjectContext context) {
        assertTrue(language.available(context));
        session.close();
        session = null;
        assertFalse(language.available(context));
        assertFalse(Files.exists(root.resolve(".studio/lsp.json")));
    }

    @AfterEach
    void close() {
        try {
            if (session != null) session.close();
            if (language != null) language.close();
        } finally {
            workers.shutdownNow();
        }
    }

    void acquire() {
        assertTrue(session.automation().grant(false).toCompletableFuture().join().success());
        task = session.automation().acquire().task().value();
    }

    JsonNode query(String operation, Map<String, Object> parameters) {
        return mapper.valueToTree(queries.query(root, task, operation, parameters));
    }

    Map<String, Object> at(int line, int character) {
        return Map.of(
                "uri",
                source.toUri().toString(),
                "position",
                Map.of("line", line, "character", character));
    }

    @Test
    void bundledSourcesAreReadableAcrossConnectionsAndOwnedByTheTask() throws Exception {
        Files.writeString(
                source, "import { Gfx } from @sdk:gfx;\nfn main() -> void { Gfx.clear(0); }\n");
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn main() -> void;\n");
        acquire();
        final var definition = query("definition", at(1, 24)).path("result");
        assertFalse(definition.isEmpty(), definition.toString());
        final String uri = definition.get(0).path("uri").asText();
        assertTrue(uri.startsWith("prometeu-source:"), uri);
        final var content = query("readExternalSource", Map.of("uri", uri)).path("result");
        assertTrue(content.path("descriptor").path("readOnly").asBoolean());
        assertEquals("bundled", content.path("descriptor").path("origin").asText());
        final String text = content.path("text").asText();
        final int offset = text.indexOf("LowGfx.clear") + "LowGfx.".length();
        assertTrue(offset > "LowGfx.".length());
        final String prefix = text.substring(0, offset);
        final var position =
                Map.of(
                        "line",
                        (int) prefix.chars().filter(c -> c == '\n').count(),
                        "character",
                        offset - prefix.lastIndexOf('\n') - 1);
        final var request = Map.<String, Object>of("uri", uri, "position", position);
        assertTrue(query("hover", request).path("result").toString().contains("clear"));
        final var host = query("definition", request).path("result");
        assertFalse(host.isEmpty());
        assertTrue(
                query("readExternalSource", Map.of("uri", host.get(0).path("uri").asText()))
                        .path("result")
                        .path("text")
                        .asText()
                        .contains("declare host LowGfx"));
        assertEquals(
                AutomationFailure.Code.READ_ONLY_SCOPE,
                assertThrows(AutomationException.class, () -> query("formatting", request))
                        .failure()
                        .code());
        session.automation().reclaim().toCompletableFuture().join();
        acquire();
        assertEquals(
                AutomationFailure.Code.OUTSIDE_PROJECT_SCOPE,
                assertThrows(
                                AutomationException.class,
                                () -> query("readExternalSource", Map.of("uri", uri)))
                        .failure()
                        .code());
    }

    @Test
    void diagnosticsAndNavigationSeeSavedChangesOverTheActualServer() throws Exception {
        acquire();
        assertTrue(query("diagnostics", at(0, 0)).path("result").isArray());
        var definition = query("definition", at(1, 26)).path("result");
        assertFalse(definition.isEmpty(), definition.toString());
        assertEquals(source.toUri().toString(), definition.get(0).path("uri").asText());
        Files.writeString(source, "fn main( {");
        assertFalse(query("diagnostics", at(0, 0)).path("result").isEmpty());
        Files.writeString(source, CODE.replace("helper", "renamed"));
        Files.writeString(
                source.resolveSibling("mod.barrel"),
                "pub fn renamed() -> int;\npub fn main() -> int;\n");
        var symbols = query("documentSymbols", at(0, 0)).path("result");
        assertTrue(symbols.toString().contains("renamed"), symbols.toString());
        assertFalse(symbols.toString().contains("helper"), symbols.toString());
    }

    @Test
    void validEmptyDocumentIsSuccessfulEvaluatedAnalysis() throws Exception {
        Files.writeString(source, "");
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn frame() -> void;\n");
        Files.writeString(source.resolveSibling("frame.pbs"), "[Frame] fn frame() -> void {}\n");
        acquire();
        var reply = query("diagnostics", Map.of("uri", source.toUri().toString()));
        assertTrue(reply.path("result").isEmpty(), reply.toString());
        assertTrue(reply.path("analysis").path("issues").isEmpty(), reply.toString());
        assertEquals(
                "passed", reply.path("analysis").path("summary").path("validationStatus").asText());
        assertEquals(
                0, reply.path("analysis").path("summary").path("counts").path("errors").asInt());
    }

    @Test
    void renameProposalDoesNotWriteFiles() throws Exception {
        acquire();
        var rename = new HashMap<>(at(1, 26));
        rename.put("newName", "renamed");
        assertTrue(query("rename", rename).path("result").has("changes"));
        assertEquals(CODE, Files.readString(source));
    }

    @Test
    void hierarchyIdsBelongToTheTaskAndDisappearOnReturn() {
        acquire();
        var prepared = query("prepareCallHierarchy", at(0, 4)).path("result");
        assertFalse(prepared.isEmpty(), prepared.toString());
        String id = prepared.get(0).path("itemId").asText();
        assertFalse(id.isBlank());
        assertFalse(query("incomingCalls", Map.of("itemId", id)).path("result").isEmpty());
        assertEquals(
                "outgoingCalls",
                query("outgoingCalls", Map.of("itemId", id)).path("operation").asText());
        session.automation().reclaim().toCompletableFuture().join();
        acquire();
        assertThrows(
                IllegalArgumentException.class, () -> query("incomingCalls", Map.of("itemId", id)));
    }

    @Test
    void savedUtf16PositionsAndOrderedRangesAreValidatedByTheRealAdapter() throws Exception {
        Files.writeString(source, "// 😀\r\n" + CODE);
        acquire();
        // The emoji occupies UTF-16 offsets 3 and 4; offset 4 splits its pair.
        assertEquals("hover", query("hover", at(0, 5)).path("operation").asText());
        assertThrows(IllegalArgumentException.class, () -> query("hover", at(0, 4)));
        assertThrows(IllegalArgumentException.class, () -> query("hover", at(0, 6)));
        var parameters =
                Map.<String, Object>of(
                        "uri",
                        source.toUri().toString(),
                        "range",
                        Map.of(
                                "start",
                                Map.of("line", 1, "character", 10),
                                "end",
                                Map.of("line", 1, "character", 0)));
        assertThrows(IllegalArgumentException.class, () -> query("codeActions", parameters));
    }

    @Test
    void admissionUnsupportedOperationsAndSourceScopeAreExplicit() throws Exception {
        assertThrows(
                ControlDeniedException.class,
                () -> queries.query(root, "ungranted", "diagnostics", at(0, 0)));
        acquire();
        assertThrows(
                ControlDeniedException.class,
                () -> queries.query(root, "wrong-task", "diagnostics", at(0, 0)));
        for (String operation : List.of("callHierarchy", "typeHierarchy"))
            assertEquals(
                    AutomationFailure.Code.UNSUPPORTED_CAPABILITY,
                    assertThrows(AutomationException.class, () -> query(operation, at(0, 0)))
                            .failure()
                            .code());
        Path outside = temporary.resolve("outside.pbs");
        Files.writeString(outside, CODE);
        assertEquals(
                AutomationFailure.Code.OUTSIDE_PROJECT_SCOPE,
                assertThrows(
                                AutomationException.class,
                                () ->
                                        query(
                                                "diagnostics",
                                                Map.of("uri", outside.toUri().toString())))
                        .failure()
                        .code());
        assertThrows(IllegalArgumentException.class, () -> query("definition", at(999, 0)));
        var context = InProcessLanguageWorkspace.context(session.projectReference());
        closeLanguageAndAssertUnavailable(context);
        assertEquals(
                AutomationFailure.Code.PROJECT_NOT_OPEN,
                assertThrows(AutomationException.class, () -> query("diagnostics", at(0, 0)))
                        .failure()
                        .code());
    }

    @Test
    void mcpDispatchPreservesTaskFailuresAndReturnsNeutralLspResults() {
        var tools =
                new McpToolRegistry(
                        new McpToolCatalog(mapper),
                        mapper,
                        McpLanguageTools.handlers(queries, mapper));
        var arguments =
                mapper.createObjectNode()
                        .put("projectRoot", root.toString())
                        .put("taskId", "missing")
                        .put("operation", "diagnostics");
        arguments.putObject("parameters").put("uri", source.toUri().toString());
        var denied = tools.call("studio_language_query", arguments).wire();
        assertEquals(
                "INVALID_TASK",
                denied.path("structuredContent").path("error").path("code").asText());
        acquire();
        arguments.put("taskId", task);
        var success = tools.call("studio_language_query", arguments).wire();
        assertFalse(success.path("isError").asBoolean(), success.toString());
        assertTrue(success.path("structuredContent").path("value").path("result").isArray());
        session.automation().reclaim().toCompletableFuture().join();
        assertEquals(
                "INVALID_TASK",
                tools.call("studio_language_query", arguments)
                        .wire()
                        .path("structuredContent")
                        .path("error")
                        .path("code")
                        .asText());
    }

    @Test
    void authenticatedHttpToolUsesTheRealLspButDoesNotGrantTaskAuthority() throws Exception {
        var handlers = new HashMap<>(McpLanguageTools.handlers(queries, mapper));
        handlers.putAll(McpProjectKnowledgeTools.handlers(knowledge, mapper));
        var tools = new McpToolRegistry(new McpToolCatalog(mapper), mapper, handlers);
        try (var server = new LocalMcpServer(mapper, tools);
                var client = HttpClient.newHttpClient()) {
            server.start();
            var credential = server.credentials().prepare(root.toRealPath());
            credential.activate();
            httpAuthorization = "Bearer " + credential.secret();
            var initialize =
                    mapper.createObjectNode()
                            .put("jsonrpc", "2.0")
                            .put("id", 1)
                            .put("method", "initialize");
            var setup = initialize.putObject("params").put("protocolVersion", "2025-06-18");
            setup.putObject("capabilities");
            setup.putObject("clientInfo").put("name", "language-test").put("version", "1");
            var initialized = post(client, server, null, initialize);
            assertTrue(
                    mapper.readTree(initialized.body())
                            .path("result")
                            .path("instructions")
                            .asText()
                            .contains("languageQuery"));
            String connection = initialized.headers().firstValue("Mcp-Session-Id").orElseThrow();
            post(
                    client,
                    server,
                    connection,
                    mapper.createObjectNode()
                            .put("jsonrpc", "2.0")
                            .put("method", "notifications/initialized"));
            var list =
                    mapper.createObjectNode()
                            .put("jsonrpc", "2.0")
                            .put("id", 10)
                            .put("method", "tools/list");
            JsonNode languageDescriptor = null;
            for (var descriptor :
                    mapper.readTree(post(client, server, connection, list).body())
                            .path("result")
                            .path("tools"))
                if (descriptor.path("name").asText().equals("studio_language_query"))
                    languageDescriptor = descriptor;
            assertNotNull(languageDescriptor);
            assertEquals(
                    20,
                    languageDescriptor
                            .path("inputSchema")
                            .path("properties")
                            .path("operation")
                            .path("enum")
                            .size());
            var contextRequest =
                    mapper.createObjectNode()
                            .put("jsonrpc", "2.0")
                            .put("id", 11)
                            .put("method", "tools/call");
            contextRequest
                    .putObject("params")
                    .put("name", "studio_project_context")
                    .putObject("arguments")
                    .put("projectRoot", root.toString());
            var context =
                    mapper.readTree(post(client, server, connection, contextRequest).body())
                            .path("result")
                            .path("structuredContent")
                            .path("value");
            assertEquals(
                    languageDescriptor.path("inputSchema").path("properties").path("parameters"),
                    context.path("languageQuery").path("parametersSchema"));
            JsonNode symbols = null;
            for (var operation : context.path("languageQuery").path("operations"))
                if (operation.path("operation").asText().equals("documentSymbols"))
                    symbols = operation;
            assertNotNull(symbols);
            assertEquals(mapper.valueToTree(List.of("uri")), symbols.path("requiredParameters"));
            assertEquals("documentSymbols", symbols.path("capability").asText());
            assertEquals(ControlState.MANUAL, session.automation().snapshot().state());
            var request =
                    mapper.createObjectNode()
                            .put("jsonrpc", "2.0")
                            .put("id", 2)
                            .put("method", "tools/call");
            var args =
                    request.putObject("params")
                            .put("name", "studio_language_query")
                            .putObject("arguments")
                            .put("projectRoot", root.toString())
                            .put("taskId", "ungranted")
                            .put("operation", "documentSymbols");
            args.putObject("parameters").put("uri", source.toUri().toString());
            var denied =
                    mapper.readTree(post(client, server, connection, request).body())
                            .path("result");
            assertEquals(
                    "INVALID_TASK",
                    denied.path("structuredContent").path("error").path("code").asText());
            acquire();
            args.put("taskId", task);
            var result =
                    mapper.readTree(post(client, server, connection, request).body())
                            .path("result");
            assertFalse(result.path("isError").asBoolean(), result.toString());
            assertTrue(
                    result.path("structuredContent")
                            .path("value")
                            .path("result")
                            .toString()
                            .contains("helper"));
            args.put("operation", "callHierarchy");
            var rejected = mapper.readTree(post(client, server, connection, request).body());
            assertEquals(-32602, rejected.path("error").path("code").asInt(), rejected.toString());
        }
    }

    private HttpResponse<String> post(
            HttpClient client, LocalMcpServer server, String connection, JsonNode body)
            throws Exception {
        var request =
                HttpRequest.newBuilder(server.connection().endpoint())
                        .timeout(Duration.ofSeconds(15))
                        .header("Authorization", httpAuthorization)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .header("MCP-Protocol-Version", "2025-06-18");
        if (connection != null) request.header("Mcp-Session-Id", connection);
        return client.send(
                request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void reclaimCancelsTheQueryAndEndsTaskResourcesAfterTheWorkerStops() throws Exception {
        var entered = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var cleaned = new AtomicBoolean();
        var slow =
                new TaskLanguageQueries(
                        access,
                        new LanguageQueryPort() {
                            @Override
                            public Map<String, Object> query(
                                    TaskIdentity task, String operation, Map<String, Object> params)
                                    throws Exception {
                                entered.countDown();
                                try {
                                    new CountDownLatch(1).await();
                                    return Map.of();
                                } finally {
                                    stopped.countDown();
                                }
                            }

                            @Override
                            public void endTask(TaskIdentity task) {
                                assertEquals(0, stopped.getCount());
                                cleaned.set(true);
                            }
                        });
        acquire();
        var pending = workers.submit(() -> slow.query(root, task, "diagnostics", at(0, 0)));
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        assertEquals(
                ControlResult.Status.BUSY,
                assertThrows(
                                ControlDeniedException.class,
                                () -> queries.query(root, task, "diagnostics", at(0, 0)))
                        .status());
        assertTrue(
                session.automation()
                        .reclaim()
                        .toCompletableFuture()
                        .get(2, TimeUnit.SECONDS)
                        .success());
        assertThrows(ExecutionException.class, () -> pending.get(2, TimeUnit.SECONDS));
        assertTrue(cleaned.get());
        assertEquals(ControlState.MANUAL, session.automation().snapshot().state());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void externalDependencyNavigationIsReadableButRefactoringIsReadOnly(boolean inWorkspace)
            throws Exception {
        Path lib =
                Files.createDirectories(
                                inWorkspace
                                        ? root.resolve(".workspace/repos/lib")
                                        : temporary.resolve("lib"))
                        .toRealPath();
        manifest(lib, "lib", List.of());
        Path module = Files.createDirectories(lib.resolve("src/shared"));
        Path declaration = module.resolve("main.pbs");
        Files.writeString(
                declaration,
                "// á 😀\r\nfn answer() -> int { return helper(); }\r\nfn helper() -> int { return 42; }\r\n");
        Files.writeString(module.resolve("mod.barrel"), "pub fn answer() -> int;\n");
        manifest(
                root,
                "app",
                List.of(Map.of("path", inWorkspace ? ".workspace/repos/lib" : "../lib")));
        Files.createDirectories(root.resolve(".workspace/repos"));
        Files.writeString(root.resolve(".workspace/repos/registry.json"), "{}");
        Files.writeString(
                source,
                "import { answer } from @lib:shared;\nfn main() -> int { return answer(); }\n");
        Files.writeString(source.resolveSibling("mod.barrel"), "pub fn main() -> int;\n");
        acquire();
        var locations = query("definition", at(1, 26)).path("result");
        assertFalse(locations.isEmpty(), locations.toString());
        assertTrue(locations.get(0).path("uri").asText().startsWith("prometeu-source:"));
        assertEquals(
                Files.readString(declaration),
                query("readExternalSource", Map.of("uri", locations.get(0).path("uri").asText()))
                        .path("result")
                        .path("text")
                        .asText());
        final String externalUri = locations.get(0).path("uri").asText();
        assertEquals(1, locations.get(0).path("range").path("start").path("line").asInt());
        final var nested =
                query(
                                "definition",
                                Map.of(
                                        "uri",
                                        externalUri,
                                        "position",
                                        Map.of("line", 1, "character", 28)))
                        .path("result");
        assertFalse(nested.isEmpty(), nested.toString());
        assertEquals(2, nested.get(0).path("range").path("start").path("line").asInt());
        assertEquals(
                "documentSymbols",
                query("documentSymbols", Map.of("uri", declaration.toUri().toString()))
                        .path("operation")
                        .asText());
        assertEquals(
                AutomationFailure.Code.READ_ONLY_SCOPE,
                assertThrows(
                                AutomationException.class,
                                () ->
                                        query(
                                                "formatting",
                                                Map.of("uri", declaration.toUri().toString())))
                        .failure()
                        .code());
        final Path alias =
                Files.createSymbolicLink(root.resolve("src/dependency-alias.pbs"), declaration);
        assertEquals(
                AutomationFailure.Code.READ_ONLY_SCOPE,
                assertThrows(
                                AutomationException.class,
                                () -> query("formatting", Map.of("uri", alias.toUri().toString())))
                        .failure()
                        .code());
        var rename = new HashMap<>(at(1, 26));
        rename.put("newName", "renamed");
        assertEquals(
                AutomationFailure.Code.READ_ONLY_SCOPE,
                assertThrows(AutomationException.class, () -> query("rename", rename))
                        .failure()
                        .code());
        final String oldText = Files.readString(declaration);
        Files.writeString(declaration, "// changed revision\n" + oldText);
        assertThrows(
                AutomationException.class,
                () -> query("readExternalSource", Map.of("uri", externalUri)));
        final var renewed = query("definition", at(1, 26)).path("result");
        assertNotEquals(externalUri, renewed.get(0).path("uri").asText());
        assertEquals(2, renewed.get(0).path("range").path("start").path("line").asInt());
    }

    private void manifest(Path path, String name, List<?> dependencies) throws Exception {
        mapper.writeValue(
                path.resolve("prometeu.json").toFile(),
                Map.of(
                        "name",
                        name,
                        "version",
                        "1.0.0",
                        "language",
                        "pbs",
                        "stdlib",
                        "1",
                        "target",
                        "Game",
                        "manifest_version",
                        2,
                        "app_id",
                        "12345678-1234-4234-8234-1234deadbeef",
                        "identity_sha256",
                        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                        "dependencies",
                        dependencies));
    }
}
