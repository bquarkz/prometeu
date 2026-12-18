package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import p.studio.AppMode;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.app.StudioApplicationConfiguration;
import p.studio.app.mcp.*;
import p.studio.compiler.FrontendRegistryService;
import p.studio.core.project.ProjectLocalStudioSetupStore;

/** Human and authenticated MCP runs share the neutral guest-test service. */
@Tag("integration")
class GuestTestsDesktopTest {
    @TempDir Path root;

    @Test
    void manualAndAgentRunsShareResultsAndTranscriptWhileGrantBlocksManualAccess()
            throws Exception {
        root = root.toRealPath();
        String prefix = "pbs:example:game:1:isolated-tests/";
        for (var reference :
                FrontendRegistryService.require("pbs")
                        .documentation()
                        .orElseThrow()
                        .references(1, AppMode.Game))
            if (reference.id().startsWith(prefix)) {
                Path dest = root.resolve(reference.id().substring(prefix.length()));
                Files.createDirectories(dest.getParent());
                Files.writeString(dest, reference.text());
            }
        try (var app =
                new SpringApplicationBuilder(StudioApplicationConfiguration.class)
                        .web(WebApplicationType.NONE)
                        .headless(false)
                        .run()) {
            var ref = app.getBean(ProjectCatalog.class).openProject(root);
            String install = System.getProperty("studio.test.runtimeInstall", "");
            assertFalse(install.isBlank());
            app.getBean(ProjectLocalStudioSetupStore.class)
                    .save(ref, new ProjectLocalStudioSetup(install, null));
            try (var project = app.getBean(ProjectSessionFactory.class).open(ref);
                    var client = HttpClient.newHttpClient()) {
                var tools = app.getBean(GuestTestTools.class);
                assertSame(tools, project.guestTestTools().orElseThrow());
                var manual =
                        tools.start(
                                root,
                                null,
                                "manual-pass",
                                new GuestTestTools.Request(
                                        "life",
                                        120,
                                        1,
                                        30_000,
                                        GuestTestTools.Media.memory_fresh,
                                        null,
                                        false));
                await(() ->
                        tools.get(
                                        root,
                                        null,
                                        new OperationLookup(manual.operation().id().value(), null))
                                .workerTerminated());
                var manualResult =
                        tools.get(
                                root,
                                null,
                                new OperationLookup(manual.operation().id().value(), null));
                assertEquals(
                        GuestTests.CaseState.passed,
                        manualResult.result().verdict(),
                        manualResult.toString());
                try {
                    assertTrue(
                            project.automation()
                                    .grant(false)
                                    .toCompletableFuture()
                                    .get(5, TimeUnit.SECONDS)
                                    .success());
                    var mapper = app.getBean(ObjectMapper.class);
                    var server = app.getBean(LocalMcpServer.class);
                    String credential = ProjectConnectionFiles.read(root, mapper).credential();
                    var initialize = rpc(mapper, "initialize");
                    var p = initialize.putObject("params").put("protocolVersion", "2025-06-18");
                    p.putObject("capabilities");
                    p.putObject("clientInfo").put("name", "tests-desktop").put("version", "1");
                    var connected = post(client, server, mapper, credential, null, initialize);
                    String connection =
                            connected.headers().firstValue("Mcp-Session-Id").orElseThrow();
                    var initialized =
                            mapper.createObjectNode()
                                    .put("jsonrpc", "2.0")
                                    .put("method", "notifications/initialized");
                    assertEquals(
                            202,
                            post(client, server, mapper, credential, connection, initialized)
                                    .statusCode());
                    JsonNode acquired =
                            call(
                                    client,
                                    server,
                                    mapper,
                                    credential,
                                    connection,
                                    "studio_control_acquire",
                                    mapper.createObjectNode().put("projectRoot", root.toString()));
                    String task = acquired.path("taskId").asText();
                    assertFalse(task.isBlank());
                    var args =
                            mapper.createObjectNode()
                                    .put("projectRoot", root.toString())
                                    .put("taskId", task)
                                    .put("clientRequestId", "agent-known-fail");
                    args.set(
                            "request",
                            mapper.valueToTree(
                                    new GuestTestTools.Request(
                                            "life-fail",
                                            120,
                                            1,
                                            30_000,
                                            GuestTestTools.Media.memory_fresh,
                                            null,
                                            false)));
                    var receipt =
                            call(
                                    client,
                                    server,
                                    mapper,
                                    credential,
                                    connection,
                                    "studio_tests_start",
                                    args);
                    var duplicate =
                            call(
                                    client,
                                    server,
                                    mapper,
                                    credential,
                                    connection,
                                    "studio_tests_start",
                                    args);
                    assertEquals(receipt.path("operationId"), duplicate.path("operationId"));
                    var lookup =
                            mapper.createObjectNode()
                                    .put("projectRoot", root.toString())
                                    .put("taskId", task)
                                    .put("clientRequestId", "agent-known-fail");
                    await(() ->
                            tools.get(root, task, new OperationLookup(null, "agent-known-fail"))
                                    .workerTerminated());
                    var result =
                            call(
                                    client,
                                    server,
                                    mapper,
                                    credential,
                                    connection,
                                    "studio_tests_get",
                                    lookup);
                    assertEquals("failed", result.path("result").path("verdict").asText());
                    var core = tools.get(root, task, new OperationLookup(null, "agent-known-fail"));
                    var coreSummary =
                            (ObjectNode) mapper.readTree(mapper.writeValueAsString(core.result()));
                    coreSummary.remove("transcript");
                    assertEquals(coreSummary, result.path("result"));
                    assertEquals(8, result.path("transcriptTotal").asInt());
                    var page =
                            call(
                                    client,
                                    server,
                                    mapper,
                                    credential,
                                    connection,
                                    "studio_tests_transcript",
                                    lookup.deepCopy().put("offset", 0).put("limit", 128));
                    assertEquals(8, page.path("events").size());
                    assertEquals(
                            mapper.readTree(mapper.writeValueAsString(core.result().transcript())),
                            page.path("events"));
                    assertFalse(project.automation().snapshot().manualAllowed());
                    assertTrue(
                            tools.list(root, task).stream()
                                    .anyMatch(
                                            v -> v.operation().id().equals(core.operation().id())));
                    Path output = Path.of("build/guest-tests-qualification/desktop");
                    Files.createDirectories(output);
                    mapper.writeValue(output.resolve("mcp-failed-result.json").toFile(), result);
                    mapper.writeValue(output.resolve("mcp-transcript.json").toFile(), page);
                } finally {
                    project.automation().reclaim().toCompletableFuture().get(5, TimeUnit.SECONDS);
                }
            }
        }
    }

    static ObjectNode rpc(ObjectMapper mapper, String method) {
        return mapper.createObjectNode()
                .put("jsonrpc", "2.0")
                .put("id", UUID.randomUUID().toString())
                .put("method", method);
    }

    static HttpResponse<String> post(
            HttpClient client,
            LocalMcpServer server,
            ObjectMapper mapper,
            String token,
            String connection,
            JsonNode body)
            throws Exception {
        var request =
                HttpRequest.newBuilder(server.connection().endpoint())
                        .timeout(Duration.ofSeconds(15))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .header("MCP-Protocol-Version", "2025-06-18");
        if (connection != null) request.header("Mcp-Session-Id", connection);
        return client.send(
                request.POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    static JsonNode call(
            HttpClient client,
            LocalMcpServer server,
            ObjectMapper mapper,
            String token,
            String connection,
            String tool,
            ObjectNode args)
            throws Exception {
        var body = rpc(mapper, "tools/call");
        body.putObject("params").put("name", tool).set("arguments", args);
        var response = post(client, server, mapper, token, connection, body);
        assertEquals(200, response.statusCode());
        var parsed = mapper.readTree(response.body());
        assertFalse(parsed.has("error"), parsed.toString());
        var result = parsed.path("result");
        assertFalse(result.path("isError").asBoolean(), result.toString());
        return result.path("structuredContent").path("value");
    }

    interface Check {
        boolean get() throws Exception;
    }

    static void await(Check condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < end) {
            if (condition.get()) return;
            Thread.sleep(10);
        }
        fail("Desktop/shared service condition did not converge");
    }
}
