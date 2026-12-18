package p.studio.app.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import p.studio.api.assets.*;
import p.studio.app.assets.AssetBatchJson;

/** Thin current-task transport; no file mutation, packer validation or budget counting here. */
public final class McpAssetAuthoringTools {
    private McpAssetAuthoringTools() {}

    public static Map<String, Function<JsonNode, McpToolResult>> handlers(
            AssetAuthoringService service, ObjectMapper original) {
        ObjectMapper json = AssetBatchJson.mapper(original);
        var handlers = new LinkedHashMap<String, Function<JsonNode, McpToolResult>>();
        handlers.put(
                "studio_assets_catalog",
                a -> {
                    var assets = service.catalog(root(a), task(a));
                    int offset = a.path("offset").asInt(0), limit = a.path("limit").asInt(128);
                    if (offset < 0 || offset > assets.size() || limit < 1 || limit > 1024)
                        throw new IllegalArgumentException("Invalid bounded catalog page");
                    int end = Math.min(assets.size(), offset + limit);
                    return ok(
                            json,
                            Map.of(
                                    "assets",
                                    assets.subList(offset, end),
                                    "offset",
                                    offset,
                                    "total",
                                    assets.size(),
                                    "hasMore",
                                    end < assets.size()));
                });
        handlers.put(
                "studio_assets_revision",
                a -> ok(json, Map.of("revision", service.revision(root(a), task(a)))));
        handlers.put(
                "studio_assets_artifacts",
                a ->
                        ok(
                                json,
                                Map.of(
                                        "artifacts",
                                        a.hasNonNull("batchId")
                                                ? service.previewArtifacts(
                                                        root(a),
                                                        task(a),
                                                        a.path("batchId").asText(),
                                                        AssetReference.of(
                                                                a.path("assetReference").asText()))
                                                : service.artifacts(
                                                        root(a),
                                                        task(a),
                                                        AssetReference.of(
                                                                a.path("assetReference")
                                                                        .asText())))));
        handlers.put(
                "studio_assets_inspect",
                a ->
                        ok(
                                json,
                                Map.of(
                                        "details",
                                        service.inspect(
                                                root(a),
                                                task(a),
                                                AssetReference.of(
                                                        a.path("assetReference").asText())))));
        handlers.put(
                "studio_assets_dependencies",
                a ->
                        ok(
                                json,
                                Map.of(
                                        "ownership",
                                        service.dependencies(
                                                root(a),
                                                task(a),
                                                AssetReference.of(
                                                        a.path("assetReference").asText())))));
        handlers.put("studio_assets_budget", a -> ok(json, service.budget(root(a), task(a))));
        handlers.put(
                "studio_assets_preview",
                a ->
                        ok(
                                json,
                                service.preview(
                                        root(a),
                                        task(a),
                                        a.path("clientRequestId").asText(),
                                        decode(
                                                json,
                                                a.path("request"),
                                                AssetBatches.Request.class))));
        handlers.put(
                "studio_assets_preview_get",
                a -> ok(json, service.preview(root(a), task(a), a.path("batchId").asText())));
        handlers.put(
                "studio_assets_commit",
                a ->
                        ok(
                                json,
                                service.commit(
                                        root(a),
                                        task(a),
                                        a.path("clientRequestId").asText(),
                                        a.path("batchId").asText(),
                                        decode(
                                                json,
                                                a.path("expectedRevision"),
                                                AssetBatches.Revision.class))));
        handlers.put(
                "studio_assets_result",
                a -> ok(json, service.result(root(a), task(a), a.path("batchId").asText())));
        return handlers;
    }

    private static <T> T decode(ObjectMapper mapper, JsonNode value, Class<T> type) {
        try {
            return mapper.treeToValue(value, type);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid asset request", invalid);
        }
    }

    private static McpToolResult ok(ObjectMapper mapper, Object value) {
        return McpToolResult.success(mapper, (ObjectNode) mapper.valueToTree(value));
    }

    private static Path root(JsonNode a) {
        return Path.of(a.path("projectRoot").asText());
    }

    private static String task(JsonNode a) {
        String task = a.path("taskId").asText();
        if (task.isBlank()) throw new IllegalArgumentException("Current taskId required");
        return task;
    }
}
