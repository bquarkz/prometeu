package p.studio.app.mcp.stdio;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.mcp.McpContractAssertions.assertValidResult;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.CanonicalCapture;
import p.studio.app.mcp.*;

@Tag("integration")
class StudioMcpStdioTest {
    @TempDir Path temporary;
    final ObjectMapper mapper = new ObjectMapper();
    Path root;

    @BeforeEach
    void project() throws Exception {
        root = temporary.toRealPath();
        Files.writeString(root.resolve("prometeu.json"), "{}");
    }

    LocalMcpServer server(AtomicInteger calls, String image) {
        return new LocalMcpServer(
                mapper,
                new McpToolRegistry(
                        new McpToolCatalog(mapper),
                        mapper,
                        Map.of(
                                "studio_project_context",
                                args -> {
                                    calls.incrementAndGet();
                                    return McpToolResult.successWithCapture(
                                            mapper,
                                            mapper.createObjectNode()
                                                    .put(
                                                            "projectRoot",
                                                            args.path("projectRoot").asText()),
                                            new CanonicalCapture(
                                                    "session",
                                                    "build",
                                                    1,
                                                    1,
                                                    1,
                                                    1,
                                                    1,
                                                    Base64.getDecoder().decode(image)),
                                            false);
                                })));
    }

    @Test
    void coldProcessDiscoversLaterGrantPreservesLargeImagesAndSurvivesRestart() throws Exception {
        var count = new AtomicInteger();
        String pixels = "A".repeat(1024 * 1024 + 100);
        try (var process = new Connector(root);
                var server = server(count, pixels)) {
            process.initialize();
            assertEquals(
                    48,
                    process.request("tools/list", mapper.createObjectNode())
                            .path("result")
                            .path("tools")
                            .size());
            var waiting = process.call("studio_project_context", root);
            assertEquals(
                    "WAITING_FOR_ACCESS",
                    waiting.path("structuredContent").path("error").path("code").asText());
            assertFalse(Files.exists(root.resolve(".studio")));
            server.start();
            var publisher = new ProjectConnectionPublisher(server, mapper);
            try (var publication = publisher.prepare(root)) {
                publication.publish();
                publication.activate();
                var result = process.call("studio_project_context", root);
                assertFalse(
                        result.path("isError").asBoolean(),
                        result.path("structuredContent").toString());
                assertEquals(pixels, result.path("content").get(1).path("data").asText());
                assertEquals(
                        root.toString(),
                        result.path("structuredContent")
                                .path("value")
                                .path("projectRoot")
                                .asText());
                Path other = Files.createDirectory(root.resolve("other"));
                assertEquals(
                        "OUTSIDE_PROJECT_SCOPE",
                        process.call("studio_project_context", other)
                                .path("structuredContent")
                                .path("error")
                                .path("code")
                                .asText());
                assertEquals(1, count.get());
            }
            server.close();
            server.start();
            assertEquals(
                    "WAITING_FOR_ACCESS",
                    process.call("studio_project_context", root)
                            .path("structuredContent")
                            .path("error")
                            .path("code")
                            .asText());
            try (var fresh = publisher.prepare(root)) {
                fresh.publish();
                fresh.activate();
                assertFalse(
                        process.call("studio_project_context", root).path("isError").asBoolean());
                assertEquals(2, count.get());
            }
        }
    }

    @Test
    void invalidArgumentsAndMalformedLinesDoNotLaunchDesktopOrBreakCorrelation() throws Exception {
        try (var connector = new Connector(root)) {
            connector.send("{bad json}");
            assertEquals(-32700, connector.read().path("error").path("code").asInt());
            connector.initialize();
            assertEquals(
                    -32601,
                    connector
                            .request("no-method", mapper.createObjectNode())
                            .path("error")
                            .path("code")
                            .asInt());
            assertTrue(connector.request("ping", mapper.createObjectNode()).has("result"));
        }
        var process =
                new ProcessBuilder(
                                java(),
                                "-cp",
                                classpath(),
                                "p.studio.app.StudioLauncher",
                                "mcp",
                                "--project",
                                "relative")
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertNotEquals(0, process.exitValue());
        assertEquals(0, process.getInputStream().readAllBytes().length);
    }

    @Test
    void lostBuildResponseIsNotReplayedAndReceiptCanBeLookedUpAfterReconnect() throws Exception {
        lostBuildResponse(false);
    }

    @Test
    void failedSessionDeletionDoesNotHideLostResponseOrReplayWork() throws Exception {
        lostBuildResponse(true);
    }

    private void lostBuildResponse(boolean rejectDelete) throws Exception {
        var builds = new AtomicInteger();
        var mapper = this.mapper;
        var deletes = new AtomicInteger();
        var handlers =
                Map.<String, Function<JsonNode, McpToolResult>>of(
                        "studio_build_start",
                                args -> {
                                    builds.incrementAndGet();
                                    return McpToolResult.success(
                                            mapper,
                                            mapper.createObjectNode().put("operationId", "op-1"));
                                },
                        "studio_operation_get",
                                args ->
                                        McpToolResult.success(
                                                mapper,
                                                mapper.createObjectNode()
                                                        .put("operationId", "op-1")));
        try (var server =
                        new LocalMcpServer(
                                mapper,
                                new McpToolRegistry(new McpToolCatalog(mapper), mapper, handlers));
                var transport = HttpClient.newHttpClient()) {
            server.start();
            var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            var dropped = new AtomicBoolean();
            proxy.createContext(
                    "/mcp",
                    exchange -> {
                        try (exchange) {
                            if (exchange.getRequestMethod().equals("DELETE")) {
                                deletes.incrementAndGet();
                                if (rejectDelete) {
                                    exchange.sendResponseHeaders(503, -1);
                                    return;
                                }
                            }
                            var bytes = exchange.getRequestBody().readAllBytes();
                            var incoming =
                                    bytes.length == 0 ? mapper.nullNode() : mapper.readTree(bytes);
                            var request = HttpRequest.newBuilder(server.connection().endpoint());
                            for (String header :
                                    List.of(
                                            "Authorization",
                                            "Content-Type",
                                            "Accept",
                                            "Mcp-Session-Id",
                                            "MCP-Protocol-Version")) {
                                String value = exchange.getRequestHeaders().getFirst(header);
                                if (value != null) request.header(header, value);
                            }
                            var response =
                                    transport.send(
                                            request.method(
                                                            exchange.getRequestMethod(),
                                                            HttpRequest.BodyPublishers.ofByteArray(
                                                                    bytes))
                                                    .build(),
                                            HttpResponse.BodyHandlers.ofByteArray());
                            if (incoming.path("params")
                                            .path("name")
                                            .asText()
                                            .equals("studio_build_start")
                                    && dropped.compareAndSet(false, true)) {
                                exchange.sendResponseHeaders(200, 100);
                                return; // Committed tool, intentionally incomplete transport
                                // response.
                            }
                            response.headers()
                                    .firstValue("Mcp-Session-Id")
                                    .ifPresent(value ->
                                            exchange.getResponseHeaders()
                                                    .set("Mcp-Session-Id", value));
                            exchange.sendResponseHeaders(
                                    response.statusCode(),
                                    response.body().length == 0 ? -1 : response.body().length);
                            exchange.getResponseBody().write(response.body());
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    });
            proxy.start();
            try (var publication = new ProjectConnectionPublisher(server, mapper).prepare(root);
                    var connection =
                            new StudioMcpConnection(root, mapper, new McpToolCatalog(mapper))) {
                publication.publish();
                publication.activate();
                var path = root.resolve(ProjectConnectionFiles.RELATIVE);
                var descriptor = (ObjectNode) mapper.readTree(Files.readString(path));
                descriptor.put(
                        "endpoint", "http://127.0.0.1:" + proxy.getAddress().getPort() + "/mcp");
                Files.writeString(path, descriptor.toString());
                var args =
                        mapper.createObjectNode()
                                .put("projectRoot", root.toString())
                                .put("taskId", "task")
                                .put("clientRequestId", "intent-1");
                var unknown = connection.call("studio_build_start", args);
                assertEquals(
                        "OUTCOME_UNKNOWN",
                        unknown.path("structuredContent").path("error").path("code").asText());
                assertEquals(
                        "intent-1",
                        unknown.path("structuredContent")
                                .path("error")
                                .path("details")
                                .path("clientRequestId")
                                .asText());
                assertFalse(unknown.path("structuredContent").path("error").has("clientRequestId"));
                assertValidResult(new McpToolCatalog(mapper), "studio_build_start", unknown);
                assertEquals(
                        1,
                        deletes.get(),
                        "Discarding a failed connection must attempt DELETE exactly once");
                connection.probe();
                assertEquals(1, builds.get());
                var recovered = connection.call("studio_operation_get", args);
                assertEquals(
                        "op-1",
                        recovered
                                .path("structuredContent")
                                .path("value")
                                .path("operationId")
                                .asText());
                assertEquals(1, builds.get());
            } finally {
                proxy.stop(0);
            }
        }
    }

    @Test
    void moreThan128ClosedConnectorsReuseCapacityAndCloseCannotReconnect() throws Exception {
        var calls = new AtomicInteger();
        var catalog = new McpToolCatalog(mapper);
        try (var server = server(calls, "AAAA")) {
            server.start();
            try (var publication = new ProjectConnectionPublisher(server, mapper).prepare(root)) {
                publication.publish();
                publication.activate();
                for (int index = 0; index < 132; index++) {
                    try (var connection = new StudioMcpConnection(root, mapper, catalog)) {
                        var args = mapper.createObjectNode().put("projectRoot", root.toString());
                        var result = connection.call("studio_project_context", args);
                        assertFalse(
                                result.path("isError").asBoolean(),
                                "Connection " + index + ": " + result);
                        connection.close();
                        connection.close();
                        connection.probe();
                        var closed = connection.call("studio_project_context", args);
                        assertEquals(
                                "CLOSED",
                                closed.path("structuredContent")
                                        .path("error")
                                        .path("code")
                                        .asText());
                        assertValidResult(catalog, "studio_project_context", closed);
                    }
                }
                assertEquals(132, calls.get());
            }
        }
    }

    @Test
    void moreThan128LostResponsesCanReconnectWithoutLeakingSessionsOrReplayingCalls()
            throws Exception {
        var calls = new AtomicInteger();
        var deletes = new AtomicInteger();
        try (var server = server(calls, "AAAA");
                var transport = HttpClient.newHttpClient()) {
            server.start();
            var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            proxy.createContext(
                    "/mcp",
                    exchange -> {
                        try (exchange) {
                            var bytes = exchange.getRequestBody().readAllBytes();
                            var message =
                                    bytes.length == 0 ? mapper.nullNode() : mapper.readTree(bytes);
                            if (exchange.getRequestMethod().equals("DELETE"))
                                deletes.incrementAndGet();
                            var response = forward(server, transport, exchange, bytes);
                            if (message.path("method").asText().equals("tools/call")) {
                                assertEquals(200, response.statusCode());
                                exchange.sendResponseHeaders(200, 100);
                                return; // Lose an already executed read result.
                            }
                            relay(exchange, response);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    });
            proxy.start();
            try (var publication = new ProjectConnectionPublisher(server, mapper).prepare(root);
                    var connection =
                            new StudioMcpConnection(root, mapper, new McpToolCatalog(mapper))) {
                publication.publish();
                publication.activate();
                pointAtProxy(proxy);
                for (int index = 0; index < 132; index++) {
                    var result =
                            connection.call(
                                    "studio_project_context",
                                    mapper.createObjectNode().put("projectRoot", root.toString()));
                    assertEquals(
                            "OUTCOME_UNKNOWN",
                            result.path("structuredContent").path("error").path("code").asText(),
                            "Reconnect " + index);
                    assertValidResult(new McpToolCatalog(mapper), "studio_project_context", result);
                }
                assertEquals(132, calls.get(), "Each intentional call executes only once");
                assertEquals(132, deletes.get());
            } finally {
                proxy.stop(0);
            }
        }
    }

    @Test
    void stalledDeleteIsBoundedAndDoesNotPreventIdempotentClose() throws Exception {
        var calls = new AtomicInteger();
        var deletes = new AtomicInteger();
        var release = new CountDownLatch(1);
        try (var server = server(calls, "AAAA");
                var transport = HttpClient.newHttpClient()) {
            server.start();
            var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            proxy.createContext(
                    "/mcp",
                    exchange -> {
                        try (exchange) {
                            if (exchange.getRequestMethod().equals("DELETE")) {
                                deletes.incrementAndGet();
                                release.await(6, TimeUnit.SECONDS);
                                exchange.sendResponseHeaders(200, -1);
                                return;
                            }
                            relay(
                                    exchange,
                                    forward(
                                            server,
                                            transport,
                                            exchange,
                                            exchange.getRequestBody().readAllBytes()));
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    });
            proxy.start();
            try (var publication = new ProjectConnectionPublisher(server, mapper).prepare(root);
                    var connection =
                            new StudioMcpConnection(root, mapper, new McpToolCatalog(mapper))) {
                publication.publish();
                publication.activate();
                pointAtProxy(proxy);
                assertFalse(
                        connection
                                .call(
                                        "studio_project_context",
                                        mapper.createObjectNode()
                                                .put("projectRoot", root.toString()))
                                .path("isError")
                                .asBoolean());
                long started = System.nanoTime();
                assertDoesNotThrow(connection::close);
                assertTrue(
                        System.nanoTime() - started < TimeUnit.SECONDS.toNanos(4),
                        "DELETE has a two-second budget");
                connection.close();
                connection.probe();
                assertEquals(1, deletes.get());
                assertEquals(1, calls.get());
            } finally {
                release.countDown();
                proxy.stop(0);
            }
        }
    }

    @Test
    void descriptorReplacementDeletesThroughTheOriginalEndpoint() throws Exception {
        var calls = new AtomicInteger();
        var firstDeletes = new AtomicInteger();
        var secondDeletes = new AtomicInteger();
        try (var server = server(calls, "AAAA");
                var transport = HttpClient.newHttpClient()) {
            server.start();
            var first = relayProxy(server, transport, firstDeletes);
            var second = relayProxy(server, transport, secondDeletes);
            try (var publication = new ProjectConnectionPublisher(server, mapper).prepare(root);
                    var connection =
                            new StudioMcpConnection(root, mapper, new McpToolCatalog(mapper))) {
                publication.publish();
                publication.activate();
                pointAtProxy(first);
                var args = mapper.createObjectNode().put("projectRoot", root.toString());
                assertFalse(
                        connection
                                .call("studio_project_context", args)
                                .path("isError")
                                .asBoolean());
                pointAtProxy(second);
                assertFalse(
                        connection
                                .call("studio_project_context", args)
                                .path("isError")
                                .asBoolean());
                assertEquals(1, firstDeletes.get());
                assertEquals(0, secondDeletes.get());
                connection.close();
                assertEquals(1, secondDeletes.get());
                assertEquals(2, calls.get());
            } finally {
                first.stop(0);
                second.stop(0);
            }
        }
    }

    private static HttpServer relayProxy(
            LocalMcpServer server, HttpClient transport, AtomicInteger deletes) throws IOException {
        var proxy = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        proxy.createContext(
                "/mcp",
                exchange -> {
                    try (exchange) {
                        if (exchange.getRequestMethod().equals("DELETE")) deletes.incrementAndGet();
                        relay(
                                exchange,
                                forward(
                                        server,
                                        transport,
                                        exchange,
                                        exchange.getRequestBody().readAllBytes()));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
        proxy.start();
        return proxy;
    }

    private void pointAtProxy(HttpServer proxy) throws Exception {
        var path = root.resolve(ProjectConnectionFiles.RELATIVE);
        var descriptor = (ObjectNode) mapper.readTree(Files.readString(path));
        descriptor.put("endpoint", "http://127.0.0.1:" + proxy.getAddress().getPort() + "/mcp");
        Files.writeString(path, descriptor.toString());
    }

    private static HttpResponse<byte[]> forward(
            LocalMcpServer server, HttpClient transport, HttpExchange exchange, byte[] bytes)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(server.connection().endpoint());
        for (String header :
                List.of(
                        "Authorization",
                        "Content-Type",
                        "Accept",
                        "Mcp-Session-Id",
                        "MCP-Protocol-Version")) {
            String value = exchange.getRequestHeaders().getFirst(header);
            if (value != null) request.header(header, value);
        }
        return transport.send(
                request.method(
                                exchange.getRequestMethod(),
                                HttpRequest.BodyPublishers.ofByteArray(bytes))
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static void relay(HttpExchange exchange, HttpResponse<byte[]> response)
            throws IOException {
        response.headers()
                .firstValue("Mcp-Session-Id")
                .ifPresent(value -> exchange.getResponseHeaders().set("Mcp-Session-Id", value));
        exchange.sendResponseHeaders(
                response.statusCode(), response.body().length == 0 ? -1 : response.body().length);
        exchange.getResponseBody().write(response.body());
    }

    @Test
    void restartedInstanceCannotClaimRecoveryOfOldTaskReceipts() throws Exception {
        var calls = new AtomicInteger();
        var handlers =
                Map.<String, Function<JsonNode, McpToolResult>>of(
                        "studio_control_acquire",
                                args ->
                                        McpToolResult.success(
                                                mapper,
                                                mapper.createObjectNode()
                                                        .put(
                                                                "taskId",
                                                                UUID.randomUUID().toString())),
                        "studio_operation_get",
                                args -> {
                                    calls.incrementAndGet();
                                    return McpToolResult.success(
                                            mapper,
                                            mapper.createObjectNode().put("operationId", "fresh"));
                                });
        try (var server =
                        new LocalMcpServer(
                                mapper,
                                new McpToolRegistry(new McpToolCatalog(mapper), mapper, handlers));
                var connection =
                        new StudioMcpConnection(root, mapper, new McpToolCatalog(mapper))) {
            server.start();
            var publisher = new ProjectConnectionPublisher(server, mapper);
            String task;
            try (var publication = publisher.prepare(root)) {
                publication.publish();
                publication.activate();
                task =
                        connection
                                .call(
                                        "studio_control_acquire",
                                        mapper.createObjectNode()
                                                .put("projectRoot", root.toString()))
                                .path("structuredContent")
                                .path("value")
                                .path("taskId")
                                .asText();
            }
            server.close();
            server.start();
            try (var publication = publisher.prepare(root)) {
                publication.publish();
                publication.activate();
                var old =
                        mapper.createObjectNode()
                                .put("projectRoot", root.toString())
                                .put("taskId", task)
                                .put("clientRequestId", "old");
                assertEquals(
                        "OUTCOME_UNKNOWN",
                        connection
                                .call("studio_operation_get", old)
                                .path("structuredContent")
                                .path("error")
                                .path("code")
                                .asText());
                assertEquals(0, calls.get());
                String fresh =
                        connection
                                .call(
                                        "studio_control_acquire",
                                        mapper.createObjectNode()
                                                .put("projectRoot", root.toString()))
                                .path("structuredContent")
                                .path("value")
                                .path("taskId")
                                .asText();
                old.put("taskId", fresh);
                assertFalse(
                        connection.call("studio_operation_get", old).path("isError").asBoolean());
                assertEquals(1, calls.get());
            }
        }
    }

    @Test
    void staleIdentityAndCatalogMismatchAreRejectedBeforeToolDispatch() throws Exception {
        var calls = new AtomicInteger();
        try (var server = server(calls, "AAAA")) {
            server.start();
            try (var publication = new ProjectConnectionPublisher(server, mapper).prepare(root)) {
                publication.publish();
                publication.activate();
                Path path = root.resolve(ProjectConnectionFiles.RELATIVE);
                String valid = Files.readString(path);
                try {
                    for (String field : List.of("instanceId", "catalogFingerprint")) {
                        var invalid = (ObjectNode) mapper.readTree(valid);
                        invalid.put(field, "outdated");
                        Files.writeString(path, invalid.toString());
                        try (var connection =
                                new StudioMcpConnection(root, mapper, new McpToolCatalog(mapper))) {
                            var result =
                                    connection.call(
                                            "studio_project_context",
                                            mapper.createObjectNode()
                                                    .put("projectRoot", root.toString()));
                            assertEquals(
                                    field.equals("instanceId")
                                            ? "STALE_CONNECTION"
                                            : "VERSION_INCOMPATIBLE",
                                    result.path("structuredContent")
                                            .path("error")
                                            .path("code")
                                            .asText());
                            assertValidResult(
                                    new McpToolCatalog(mapper), "studio_project_context", result);
                        }
                    }
                    assertEquals(0, calls.get());
                } finally {
                    Files.writeString(path, valid);
                }
            }
        }
    }

    static String java() {
        return Path.of(System.getProperty("java.home"), "bin/java").toString();
    }

    static String classpath() {
        return System.getProperty("studio.test.classpath");
    }

    final class Connector implements AutoCloseable {
        final Process process;
        final BufferedReader reader;
        final BufferedWriter writer;
        final ExecutorService reads = Executors.newSingleThreadExecutor();
        final Path errors;
        int sequence;

        Connector(Path project) throws Exception {
            errors = Files.createTempFile(temporary, "stdio-", ".stderr");
            process =
                    new ProcessBuilder(
                                    java(),
                                    "-cp",
                                    classpath(),
                                    "p.studio.app.StudioLauncher",
                                    "mcp",
                                    "--project",
                                    project.toString())
                            .directory(temporary.toFile())
                            .redirectError(errors.toFile())
                            .start();
            reader = process.inputReader();
            writer = process.outputWriter();
        }

        void send(String value) throws Exception {
            writer.write(value);
            writer.newLine();
            writer.flush();
        }

        JsonNode read() throws Exception {
            String line = reads.submit(reader::readLine).get(15, TimeUnit.SECONDS);
            assertNotNull(line, Files.readString(errors));
            return mapper.readTree(line);
        }

        JsonNode request(String method, JsonNode params) throws Exception {
            var value =
                    mapper.createObjectNode()
                            .put("jsonrpc", "2.0")
                            .put("id", ++sequence)
                            .put("method", method);
            value.set("params", params);
            send(value.toString());
            var response = read();
            assertEquals(sequence, response.path("id").asInt());
            return response;
        }

        void initialize() throws Exception {
            var params = mapper.createObjectNode().put("protocolVersion", "2025-06-18");
            params.putObject("capabilities");
            params.putObject("clientInfo").put("name", "process-test").put("version", "1");
            assertEquals(
                    "2025-06-18",
                    request("initialize", params).path("result").path("protocolVersion").asText());
            send("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        }

        JsonNode call(String name, Path root) throws Exception {
            var params = mapper.createObjectNode().put("name", name);
            params.putObject("arguments").put("projectRoot", root.toString());
            var result = request("tools/call", params).path("result");
            assertValidResult(new McpToolCatalog(mapper), name, result);
            return result;
        }

        public void close() throws Exception {
            try {
                writer.close();
                assertTrue(
                        process.waitFor(10, TimeUnit.SECONDS), "EOF must terminate the connector");
                assertEquals(0, process.exitValue(), Files.readString(errors));
            } finally {
                process.destroyForcibly();
                reads.shutdownNow();
            }
        }
    }
}
