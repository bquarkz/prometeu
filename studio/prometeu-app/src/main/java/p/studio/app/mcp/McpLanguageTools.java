package p.studio.app.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import p.studio.api.automation.LanguageQueries;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;

public final class McpLanguageTools {
    private McpLanguageTools() {}
    public static Map<String, Function<JsonNode, McpToolResult>> handlers(LanguageQueries language, ObjectMapper mapper) {
        return Map.of("studio_language_query", arguments -> McpToolResult.success(mapper, mapper.valueToTree(
                language.query(Path.of(arguments.path("projectRoot").asText()), arguments.path("taskId").asText(),
                        arguments.path("operation").asText(), mapper.convertValue(arguments.path("parameters"),
                                new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {})))));
    }
}
