package p.studio.app.mcp.stdio;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import p.studio.app.mcp.*;

/** Owns only HTTP transport. Never retries a tools/call or creates task authority. */
final class StudioMcpConnection implements AutoCloseable {
    private final Path root;
    private final ObjectMapper mapper;
    private final McpToolCatalog catalog;
    private final HttpClient client =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
    private ProjectConnectionFiles.Descriptor descriptor;
    private String session;
    private Set<String> available = Set.of();
    // Diagnostic correlation only: Core remains the sole validator of task authority.
    private final LinkedHashMap<String, String> observedTaskInstances = new LinkedHashMap<>();
    private long sequence;
    private boolean closed;
    private volatile String status = "WAITING_FOR_ACCESS";

    StudioMcpConnection(Path root, ObjectMapper mapper, McpToolCatalog catalog) {
        this.root = root;
        this.mapper = mapper;
        this.catalog = catalog;
    }

    String status() {
        return status;
    }

    synchronized void probe() {
        if (closed) return;
        try {
            connect();
            exchange("ping", mapper.createObjectNode(), true, 3);
            status = "CONNECTED";
        } catch (Exception failure) {
            disconnect();
        }
    }

    synchronized JsonNode call(String tool, JsonNode arguments) {
        if (closed) return failure("CLOSED", "The connector is closed.");
        boolean dispatched = false;
        try {
            catalog.validateArguments(tool, arguments);
            try {
                if (!Path.of(arguments.path("projectRoot").asText()).toRealPath().equals(root))
                    return failure(
                            "OUTSIDE_PROJECT_SCOPE", "The connector is bound to another project.");
            } catch (IOException inaccessible) {
                return failure("INVALID_REQUEST", "Project root cannot be resolved.");
            }
            connect();
            String taskInstance = observedTaskInstances.get(arguments.path("taskId").asText());
            if (tool.equals("studio_operation_get")
                    && taskInstance != null
                    && !taskInstance.equals(descriptor.instanceId()))
                return failure(
                        "OUTCOME_UNKNOWN",
                        "Studio restarted; this task's in-memory receipts are unavailable. Obtain a fresh grant/task and decide the next intent explicitly; do not replay the old operation.");
            if (!available.contains(tool))
                return failure(
                        "UNSUPPORTED_CAPABILITY", "The live Studio does not provide this tool.");
            var params = mapper.createObjectNode().put("name", tool).set("arguments", arguments);
            dispatched = true;
            var response = exchange("tools/call", params, true, 70);
            if (response.has("error")) throw new ProtocolFailure(response.get("error"));
            status = "CONNECTED";
            var result = response.required("result");
            if (tool.equals("studio_control_acquire") && !result.path("isError").asBoolean()) {
                String task =
                        result.path("structuredContent").path("value").path("taskId").asText();
                if (!task.isBlank()) {
                    observedTaskInstances.put(task, descriptor.instanceId());
                    if (observedTaskInstances.size() > 64)
                        observedTaskInstances.remove(
                                observedTaskInstances.keySet().iterator().next());
                }
            }
            return result;
        } catch (ProtocolFailure protocol) {
            throw protocol;
        } catch (IllegalArgumentException invalid) {
            return failure("INVALID_REQUEST", "Invalid tool arguments or project root.");
        } catch (Exception unavailable) {
            disconnect();
            var result =
                    failure(
                            dispatched ? "OUTCOME_UNKNOWN" : status,
                            dispatched
                                    ? "Response unavailable; do not replay. For the same authorized task, look up operationId/clientRequestId. After Studio restart, obtain a new grant; old receipts may be unavailable."
                                    : guidance());
            if (dispatched && arguments != null && arguments.path("clientRequestId").isTextual())
                ((ObjectNode) result.path("structuredContent").path("error"))
                        .putObject("details")
                        .put("clientRequestId", arguments.path("clientRequestId").asText());
            ((ObjectNode) result.path("content").get(0))
                    .put("text", result.path("structuredContent").toString());
            return result;
        }
    }

    private String guidance() {
        return switch (status) {
            case "VERSION_INCOMPATIBLE" ->
                    "Studio and its installed connector are incompatible; update the installation.";
            case "STALE_CONNECTION" ->
                    "Connection credentials are stale or invalid; grant access again in DEV.";
            case "INVALID_DESCRIPTOR" ->
                    "Project connection data or permissions are invalid; prepare the project again.";
            default ->
                    "Open Studio and this project, then grant access in DEV. The connection will be discovered without restarting this client.";
        };
    }

    private void connect() throws Exception {
        ProjectConnectionFiles.Descriptor next;
        try {
            next = ProjectConnectionFiles.read(root, mapper);
        } catch (NoSuchFileException absent) {
            status = "WAITING_FOR_ACCESS";
            throw absent;
        } catch (IOException invalid) {
            status =
                    Files.exists(root.resolve(ProjectConnectionFiles.RELATIVE))
                            ? "INVALID_DESCRIPTOR"
                            : "WAITING_FOR_ACCESS";
            throw invalid;
        }
        if (!catalog.fingerprint().equals(next.catalogFingerprint())) {
            status = "VERSION_INCOMPATIBLE";
            throw new IOException("Incompatible catalog");
        }
        if (session != null && next.equals(descriptor)) return;
        disconnect();
        descriptor = next;
        status = "RECONNECTING";
        var params =
                mapper.createObjectNode().put("protocolVersion", LocalMcpServer.PROTOCOL_VERSION);
        params.putObject("capabilities");
        params.putObject("clientInfo").put("name", "studio-project-connector").put("version", "1");
        var result = exchange("initialize", params, true, 5).required("result");
        if (!LocalMcpServer.PROTOCOL_VERSION.equals(result.path("protocolVersion").asText())
                || !catalog.fingerprint()
                        .equals(result.path("_meta").path("catalogFingerprint").asText())) {
            status = "VERSION_INCOMPATIBLE";
            throw new IOException("Incompatible protocol");
        }
        if (!next.instanceId().equals(result.path("_meta").path("instanceId").asText())
                || !root.toString().equals(result.path("_meta").path("projectRoot").asText())) {
            status = "STALE_CONNECTION";
            throw new IOException("Wrong instance");
        }
        exchange("notifications/initialized", mapper.createObjectNode(), false, 5);
        var descriptors =
                exchange("tools/list", mapper.createObjectNode(), true, 5)
                        .path("result")
                        .path("tools");
        if (!descriptors.isArray()) throw new IOException("Invalid catalog");
        var names = new HashSet<String>();
        for (var tool : descriptors) {
            String name = tool.path("name").asText();
            if (!catalog.names().contains(name)
                    || !catalog.descriptor(name).equals(tool)
                    || !names.add(name)) {
                status = "VERSION_INCOMPATIBLE";
                throw new IOException("Incompatible tools");
            }
        }
        available = Set.copyOf(names);
        status = "CONNECTED";
    }

    private JsonNode exchange(String method, JsonNode params, boolean responseExpected, int seconds)
            throws Exception {
        var message = mapper.createObjectNode().put("jsonrpc", "2.0").put("method", method);
        if (responseExpected) message.put("id", ++sequence);
        message.set("params", params);
        var request =
                HttpRequest.newBuilder(descriptor.endpoint())
                        .timeout(Duration.ofSeconds(seconds))
                        .header("Authorization", "Bearer " + descriptor.credential())
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .header("MCP-Protocol-Version", LocalMcpServer.PROTOCOL_VERSION);
        if (session != null) request.header("Mcp-Session-Id", session);
        var pending =
                client.sendAsync(
                        request.POST(HttpRequest.BodyPublishers.ofString(message.toString()))
                                .build(),
                        info -> boundedBody());
        HttpResponse<byte[]> response;
        try {
            response = pending.get(seconds, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception failure) {
            pending.cancel(true);
            throw failure;
        }
        if (response.statusCode() != 200 && response.statusCode() != 202) {
            if (response.statusCode() == 401
                    || response.statusCode() == 403
                    || response.statusCode() == 404) status = "STALE_CONNECTION";
            throw new IOException("Connection rejected");
        }
        response.headers().firstValue("Mcp-Session-Id").ifPresent(value -> session = value);
        if (method.equals("initialize") && session == null)
            throw new IOException("Missing session identity");
        if (!responseExpected) return mapper.nullNode();
        var json = mapper.readTree(response.body());
        if (json == null
                || !"2.0".equals(json.path("jsonrpc").asText())
                || !json.path("id").isIntegralNumber()
                || !message.get("id").bigIntegerValue().equals(json.path("id").bigIntegerValue())
                || json.has("result") == json.has("error"))
            throw new IOException("Invalid response");
        return json;
    }

    private static HttpResponse.BodySubscriber<byte[]> boundedBody() {
        return new HttpResponse.BodySubscriber<>() {
            final HttpResponse.BodySubscriber<byte[]> delegate =
                    HttpResponse.BodySubscribers.ofByteArray();
            java.util.concurrent.Flow.Subscription subscription;
            long bytes;

            public java.util.concurrent.CompletionStage<byte[]> getBody() {
                return delegate.getBody();
            }

            public void onSubscribe(java.util.concurrent.Flow.Subscription value) {
                subscription = value;
                delegate.onSubscribe(value);
            }

            public void onNext(List<java.nio.ByteBuffer> buffers) {
                for (var buffer : buffers) bytes += buffer.remaining();
                if (bytes > 32L * 1024 * 1024) {
                    subscription.cancel();
                    delegate.onError(new IOException("Response too large"));
                } else delegate.onNext(buffers);
            }

            public void onError(Throwable failure) {
                delegate.onError(failure);
            }

            public void onComplete() {
                delegate.onComplete();
            }
        };
    }

    private ObjectNode failure(String code, String message) {
        var value = mapper.createObjectNode().put("isError", true);
        var data = value.putObject("structuredContent").put("status", "error");
        data.putObject("error").put("code", code).put("message", message);
        value.putArray("content").addObject().put("type", "text").put("text", data.toString());
        return value;
    }

    static final class ProtocolFailure extends RuntimeException {
        final JsonNode error;

        ProtocolFailure(JsonNode error) {
            super("Studio protocol error");
            this.error = error.deepCopy();
        }
    }

    private void disconnect() {
        if (status.equals("CONNECTED")) status = "RECONNECTING";
        String previous = session;
        session = null;
        available = Set.of();
        if (previous == null || descriptor == null) return;
        // A transport session is disposable; deleting it never releases the Core task.
        // Use the old descriptor, even when discovery has found another instance.
        java.util.concurrent.CompletableFuture<?> pending = null;
        try {
            var request =
                    HttpRequest.newBuilder(descriptor.endpoint())
                            .timeout(Duration.ofSeconds(2))
                            .header("Authorization", "Bearer " + descriptor.credential())
                            .header("Mcp-Session-Id", previous)
                            .header("MCP-Protocol-Version", LocalMcpServer.PROTOCOL_VERSION)
                            .DELETE()
                            .build();
            pending = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
            pending.get(2, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            if (pending != null) pending.cancel(true);
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            if (pending != null) pending.cancel(true); // Idle expiry recovers unreachable sessions.
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            disconnect();
        } finally {
            client.shutdownNow();
        }
    }
}
