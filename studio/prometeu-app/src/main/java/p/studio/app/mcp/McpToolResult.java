package p.studio.app.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import p.studio.api.automation.AutomationFailure;
import p.studio.api.automation.CanonicalCapture;

/** Wire projection only. Images are the same bytes held by the neutral DEV snapshot. */
public final class McpToolResult {
    private final ObjectNode wire;

    private McpToolResult(ObjectNode wire) {
        this.wire = wire;
    }

    public ObjectNode wire() {
        return wire.deepCopy();
    }

    public static McpToolResult success(ObjectMapper mapper, ObjectNode value) {
        return envelope(
                mapper,
                mapper.createObjectNode().put("status", "ok").set("value", value.deepCopy()),
                false);
    }

    public static McpToolResult failure(ObjectMapper mapper, AutomationFailure failure) {
        var data = mapper.createObjectNode().put("status", "error");
        data.set("error", mapper.valueToTree(failure));
        return envelope(mapper, data, true);
    }

    public static McpToolResult capture(
            ObjectMapper mapper, CanonicalCapture capture, boolean stale) {
        return capture(mapper, capture, stale, Map.of());
    }

    public static McpToolResult capture(
            ObjectMapper mapper,
            CanonicalCapture capture,
            boolean stale,
            Map<String, Object> facts) {
        Objects.requireNonNull(capture);
        var metadata =
                mapper.createObjectNode()
                        .put("sessionId", capture.sessionId())
                        .put("buildId", capture.buildId())
                        .put("logicalFrameIndex", capture.logicalFrameIndex())
                        .put("frameId", capture.frameId())
                        .put("width", capture.width())
                        .put("height", capture.height())
                        .put("stridePixels", capture.stridePixels())
                        .put("pixelFormat", "RGBA8888")
                        .put("mimeType", "image/png")
                        .put("stale", stale);
        facts.forEach((key, item) -> metadata.set(key, mapper.valueToTree(item)));
        var result = success(mapper, metadata);
        result.wire
                .withArray("content")
                .addObject()
                .put("type", "image")
                .put("mimeType", "image/png")
                .put("data", Base64.getEncoder().encodeToString(capture.png()));
        return result;
    }

    public static McpToolResult successWithCapture(
            ObjectMapper mapper, ObjectNode value, CanonicalCapture capture, boolean stale) {
        if (capture == null) return success(mapper, value);
        var image = capture(mapper, capture, stale);
        value.set("capture", image.wire.path("structuredContent").path("value"));
        var result = success(mapper, value);
        result.wire.withArray("content").add(image.wire.withArray("content").get(1).deepCopy());
        return result;
    }

    public static McpToolResult image(ObjectMapper mapper, ObjectNode metadata, byte[] png) {
        var result = success(mapper, metadata);
        result.wire
                .withArray("content")
                .addObject()
                .put("type", "image")
                .put("mimeType", "image/png")
                .put("data", Base64.getEncoder().encodeToString(png));
        return result;
    }

    private static McpToolResult envelope(ObjectMapper mapper, JsonNode data, boolean error) {
        var wire = mapper.createObjectNode().put("isError", error);
        wire.set("structuredContent", data);
        wire.putArray("content").addObject().put("type", "text").put("text", data.toString());
        return new McpToolResult(wire);
    }
}
