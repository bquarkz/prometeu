package p.studio.app.mcp.stdio;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.concurrent.*;
import p.studio.app.mcp.*;

/** A mode of Studio itself; no JavaFX, Spring, HTTP listener or agent runtime is started here. */
public final class StudioMcpStdio {
    private StudioMcpStdio() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 3
                || !"mcp".equals(args[0])
                || !"--project".equals(args[1])
                || !Path.of(args[2]).isAbsolute())
            throw new IllegalArgumentException("Usage: mcp --project <absolute-project-root>");
        Path root = Path.of(args[2]).toRealPath();
        if (!Files.isRegularFile(root.resolve("prometeu.json")))
            throw new IllegalArgumentException("Project manifest not found");
        run(root, System.in, System.out);
    }

    public static void run(Path root, InputStream input, OutputStream output) throws Exception {
        var mapper =
                new ObjectMapper()
                        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        mapper.getFactory()
                .setStreamReadConstraints(
                        StreamReadConstraints.builder().maxStringLength(32 * 1024 * 1024).build());
        var catalog = new McpToolCatalog(mapper);
        var timer =
                Executors.newSingleThreadScheduledExecutor(
                        Thread.ofPlatform().daemon().name("studio-mcp-discovery").factory());
        try (var connection = new StudioMcpConnection(root, mapper, catalog)) {
            timer.scheduleWithFixedDelay(connection::probe, 0, 2, TimeUnit.SECONDS);
            boolean initialized = false, negotiated = false;
            var line = new ByteArrayOutputStream();
            int next;
            while ((next = input.read()) != -1) {
                if (next != '\n') {
                    if (line.size() >= 1024 * 1024)
                        throw new IOException("MCP request exceeds limit");
                    line.write(next);
                    continue;
                }
                JsonNode message;
                try {
                    message =
                            mapper.readTree(
                                    StandardCharsets.UTF_8
                                            .newDecoder()
                                            .decode(ByteBuffer.wrap(line.toByteArray()))
                                            .toString());
                } catch (Exception malformed) {
                    line.reset();
                    write(output, error(mapper, mapper.nullNode(), -32700, "Invalid JSON"));
                    continue;
                }
                line.reset();
                if (message == null
                        || !message.isObject()
                        || !message.path("jsonrpc").isTextual()
                        || !"2.0".equals(message.path("jsonrpc").asText())
                        || !message.path("method").isTextual()
                        || message.has("id")
                                && !(message.path("id").isTextual()
                                        || message.path("id").isIntegralNumber())) {
                    write(output, error(mapper, mapper.nullNode(), -32600, "Invalid request"));
                    continue;
                }
                String method = message.path("method").asText();
                if (!message.has("id")) {
                    if (negotiated && "notifications/initialized".equals(method))
                        initialized = true;
                    continue;
                }
                var id = message.get("id");
                JsonNode result;
                if (method.equals("initialize") && !negotiated) {
                    var params = message.path("params");
                    if (!params.path("protocolVersion").isTextual()
                            || !params.path("capabilities").isObject()
                            || !params.path("clientInfo").isObject()) {
                        write(output, error(mapper, id, -32602, "Invalid initialization"));
                        continue;
                    }
                    var value =
                            mapper.createObjectNode()
                                    .put("protocolVersion", LocalMcpServer.PROTOCOL_VERSION);
                    value.putObject("capabilities").putObject("tools").put("listChanged", false);
                    value.putObject("serverInfo")
                            .put("name", "prometeu-studio")
                            .put("version", "1");
                    value.put(
                            "instructions",
                            McpConnectionGuide.INSTRUCTIONS + "\nProject root: " + root);
                    result = value;
                    negotiated = true;
                } else if (!initialized) {
                    write(output, error(mapper, id, -32600, "Initialization required"));
                    continue;
                } else if (method.equals("ping")) result = mapper.createObjectNode();
                else if (method.equals("tools/list")) {
                    var value = mapper.createObjectNode();
                    var tools = value.putArray("tools");
                    catalog.names().forEach(name -> tools.add(catalog.descriptor(name)));
                    result = value;
                } else if (method.equals("tools/call")) {
                    String tool = message.path("params").path("name").asText();
                    var arguments = message.path("params").path("arguments");
                    try {
                        catalog.validateArguments(tool, arguments);
                    } catch (IllegalArgumentException invalid) {
                        write(output, error(mapper, id, -32602, "Invalid tool arguments"));
                        continue;
                    }
                    try {
                        result = connection.call(tool, arguments);
                    } catch (StudioMcpConnection.ProtocolFailure protocol) {
                        var reply = mapper.createObjectNode().put("jsonrpc", "2.0");
                        reply.set("id", id);
                        reply.set("error", protocol.error);
                        write(output, reply);
                        continue;
                    }
                } else {
                    write(output, error(mapper, id, -32601, "Method not found"));
                    continue;
                }
                var reply = mapper.createObjectNode().put("jsonrpc", "2.0");
                reply.set("id", id);
                reply.set("result", result);
                write(output, reply);
            }
        } finally {
            timer.shutdownNow();
        }
    }

    private static JsonNode error(ObjectMapper mapper, JsonNode id, int code, String text) {
        var reply = mapper.createObjectNode().put("jsonrpc", "2.0");
        reply.set("id", id);
        reply.putObject("error").put("code", code).put("message", text);
        return reply;
    }

    private static void write(OutputStream output, JsonNode value) throws IOException {
        output.write(value.toString().getBytes(StandardCharsets.UTF_8));
        output.write('\n');
        output.flush();
    }
}
