package p.studio.app.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.HexFormat;

/** Packaged v1 contract, not a claim that every provider has been composed. */
public final class McpToolCatalog {
    private final Map<String, JsonNode> definitions;

    public McpToolCatalog(ObjectMapper mapper) {
        try (var input = getClass().getResourceAsStream("/mcp/studio-tools-v1.json")) {
            var root = mapper.readTree(Objects.requireNonNull(input, "Missing MCP contract"));
            var loaded = new LinkedHashMap<String, JsonNode>();
            for (var tool : root.required("tools")) {
                if (loaded.put(tool.required("name").asText(), tool) != null)
                    throw new IllegalStateException("Duplicate MCP tool");
                ContractSchema.validate(
                        tool.required("inputSchema"), tool.required("exampleArguments"));
            }
            definitions = Collections.unmodifiableMap(loaded);
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read packaged MCP contract", failure);
        }
    }

    public Set<String> names() {
        return definitions.keySet();
    }

    public String fingerprint() {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(LocalMcpServer.PROTOCOL_VERSION.getBytes(StandardCharsets.UTF_8));
            definitions.keySet().stream()
                    .sorted()
                    .forEach(name ->
                            digest.update(
                                    descriptor(name).toString().getBytes(StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public JsonNode definition(String name) {
        var definition = definitions.get(name);
        if (definition == null) throw new IllegalArgumentException("Unknown tool");
        return definition.deepCopy();
    }

    public ObjectNode descriptor(String name) {
        var result = (ObjectNode) definition(name);
        result.remove(List.of("authority", "exampleArguments", "exampleValue"));
        return result;
    }

    /** Shared schema and operation constraints are projected from the advertised contract. */
    public ObjectNode languageQueryDescription() {
        var definition = (ObjectNode) definition("studio_language_query");
        var schema = definition.required("inputSchema");
        var result =
                definition
                        .objectNode()
                        .put("tool", "studio_language_query")
                        .put("description", definition.required("description").asText());
        result.set(
                "parametersSchema",
                schema.required("properties").required("parameters").deepCopy());
        var operations = result.putArray("operations");
        for (var branch : schema.required("oneOf")) {
            var properties = branch.required("properties");
            var operation =
                    operations
                            .addObject()
                            .put(
                                    "operation",
                                    properties.required("operation").required("const").asText())
                            .put("capability", branch.required("x-studio-capability").asText())
                            .put("description", branch.required("description").asText());
            operation.set(
                    "requiredParameters",
                    properties.required("parameters").required("required").deepCopy());
            operation.set("parametersSchema", properties.required("parameters").deepCopy());
        }
        return result;
    }

    public void validateArguments(String name, JsonNode arguments) {
        ContractSchema.validate(definition(name).required("inputSchema"), arguments);
        var root = arguments.required("projectRoot").asText();
        if (!Path.of(root).isAbsolute())
            throw new IllegalArgumentException("projectRoot must be absolute");
    }
}
