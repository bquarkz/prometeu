package p.studio.app.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import p.studio.api.automation.*;

/** Transport projection over the same guarded service used by the project Tests workspace. */
public final class McpGuestTestTools {
    private McpGuestTestTools() {}

    public static Map<String, Function<JsonNode, McpToolResult>> handlers(
            GuestTestTools tools, ObjectMapper mapper) {
        var handlers = new LinkedHashMap<String, Function<JsonNode, McpToolResult>>();
        handlers.put(
                "studio_tests_targets",
                a -> ok(mapper, Map.of("catalog", tools.targets(root(a), task(a)))));
        handlers.put(
                "studio_tests_start",
                a -> {
                    final GuestTestTools.Request request;
                    try {
                        request =
                                mapper.treeToValue(a.path("request"), GuestTestTools.Request.class);
                    } catch (JsonProcessingException bad) {
                        throw new IllegalArgumentException("Invalid test request", bad);
                    }
                    return view(
                            mapper,
                            tools.start(
                                    root(a), task(a), a.path("clientRequestId").asText(), request));
                });
        handlers.put("studio_tests_get", a -> view(mapper, tools.get(root(a), task(a), lookup(a))));
        handlers.put(
                "studio_tests_cancel",
                a ->
                        ok(
                                mapper,
                                Map.of(
                                        "cancellationRequested",
                                        tools.cancel(
                                                root(a),
                                                task(a),
                                                a.path("operationId").asText()))));
        handlers.put(
                "studio_tests_transcript",
                a ->
                        ok(
                                mapper,
                                tools.transcript(
                                        root(a),
                                        task(a),
                                        lookup(a),
                                        a.path("offset").asInt(0),
                                        a.path("limit").asInt(128))));
        handlers.put(
                "studio_tests_shutdown",
                a -> {
                    tools.shutdown(
                            root(a),
                            task(a),
                            a.path("operationId").asText(),
                            a.path("discardUnsaved").booleanValue());
                    return ok(mapper, Map.of("runtimeClosed", true));
                });
        return handlers;
    }

    public static McpToolResult view(ObjectMapper mapper, GuestTestTools.View value) {
        var result =
                mapper.createObjectNode()
                        .put("operationId", value.operation().id().value())
                        .put("clientRequestId", value.clientRequestId())
                        .put("runId", value.runId())
                        .put("state", value.operation().state().name())
                        .put("workerTerminated", value.workerTerminated())
                        .put("runtimeRetained", value.runtimeRetained());
        result.set("progress", mapper.valueToTree(value.progress()));
        if (value.result() == null) result.putNull("result");
        else {
            ObjectNode summary = mapper.valueToTree(value.result());
            summary.remove("transcript");
            result.set("result", summary);
        }
        result.put(
                "transcriptTotal", value.result() == null ? 0 : value.result().transcript().size());
        result.put("transcriptTool", "studio_tests_transcript");
        result.set("currentObservation", mapper.valueToTree(value.currentObservation()));
        return McpToolResult.success(mapper, result);
    }

    private static McpToolResult ok(ObjectMapper mapper, Object value) {
        return McpToolResult.success(mapper, (ObjectNode) mapper.valueToTree(value));
    }

    private static Path root(JsonNode value) {
        return Path.of(value.path("projectRoot").asText());
    }

    private static String task(JsonNode value) {
        return value.path("taskId").asText();
    }

    private static OperationLookup lookup(JsonNode value) {
        return new OperationLookup(
                value.path("operationId").asText(null), value.path("clientRequestId").asText(null));
    }
}
