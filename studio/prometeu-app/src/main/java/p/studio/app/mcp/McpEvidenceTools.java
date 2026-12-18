package p.studio.app.mcp;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import p.studio.api.automation.*;

/** Existing authenticated MCP transport; all evidence authority remains in shared Core. */
public final class McpEvidenceTools {
    private McpEvidenceTools() {}

    public static Map<String, Function<JsonNode, McpToolResult>> handlers(
            EvidenceTools tools, ObjectMapper mapper) {
        var result = new LinkedHashMap<String, Function<JsonNode, McpToolResult>>();
        result.put(
                "studio_evidence_persist",
                a ->
                        ok(
                                mapper,
                                tools.persist(
                                        root(a),
                                        task(a),
                                        request(a),
                                        new OperationLookup(
                                                a.path("operationId").asText(null),
                                                a.path("sourceClientRequestId").asText(null)))));
        result.put(
                "studio_evidence_import",
                a ->
                        ok(
                                mapper,
                                tools.importReference(
                                        root(a),
                                        task(a),
                                        request(a),
                                        Path.of(a.path("path").asText()),
                                        a.path("humanGrant").asText(null))));
        result.put(
                "studio_evidence_compare",
                a ->
                        ok(
                                mapper,
                                tools.compare(
                                        root(a),
                                        task(a),
                                        request(a),
                                        a.path("expectedId").asText(),
                                        a.path("actualId").asText(),
                                        mapper.convertValue(
                                                a.path("parameters"), Evidence.Parameters.class))));
        result.put(
                "studio_evidence_list",
                a -> {
                    var all = tools.list(root(a), task(a));
                    int offset = a.path("offset").asInt(0), limit = a.path("limit").asInt(50);
                    if (offset > all.size())
                        throw new IllegalArgumentException("Offset exceeds evidence history");
                    int end = (int) Math.min((long) offset + limit, all.size());
                    return ok(
                            mapper,
                            Map.of(
                                    "publications",
                                    all.subList(offset, end),
                                    "offset",
                                    offset,
                                    "nextOffset",
                                    end,
                                    "total",
                                    all.size()));
                });
        result.put(
                "studio_evidence_metadata",
                a -> ok(mapper, tools.metadata(root(a), task(a), a.path("artifactId").asText())));
        result.put(
                "studio_evidence_read",
                a -> {
                    var read =
                            tools.read(
                                    root(a),
                                    task(a),
                                    a.path("artifactId").asText(),
                                    a.path("offset").longValue(),
                                    a.path("length").intValue());
                    return ok(
                            mapper,
                            Map.of(
                                    "artifactId",
                                    read.artifactId(),
                                    "offset",
                                    read.offset(),
                                    "totalBytes",
                                    read.totalBytes(),
                                    "base64",
                                    Base64.getEncoder().encodeToString(read.bytes())));
                });
        result.put(
                "studio_evidence_image",
                a -> {
                    String id = a.path("artifactId").asText();
                    var metadata = tools.metadata(root(a), task(a), id);
                    return McpToolResult.image(
                            mapper,
                            mapper.valueToTree(metadata),
                            tools.image(root(a), task(a), id));
                });
        result.put(
                "studio_evidence_delete",
                a -> {
                    tools.delete(root(a), task(a), a.path("publicationId").asText());
                    return ok(mapper, Map.of("deleted", true));
                });
        return result;
    }

    private static McpToolResult ok(ObjectMapper mapper, Object value) {
        return McpToolResult.success(mapper, (ObjectNode) mapper.valueToTree(value));
    }

    private static Path root(JsonNode a) {
        return Path.of(a.path("projectRoot").asText());
    }

    private static String task(JsonNode a) {
        return a.path("taskId").asText();
    }

    private static String request(JsonNode a) {
        return a.path("clientRequestId").asText();
    }
}
