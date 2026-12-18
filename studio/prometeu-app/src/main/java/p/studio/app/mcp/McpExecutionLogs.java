package p.studio.app.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.function.Function;
import p.studio.api.automation.AutomationException;
import p.studio.api.execution.ExecutionLogQuery;
import p.studio.api.execution.ExecutionLogSeverity;
import p.studio.api.execution.LogValue;
import p.studio.app.runtime.HeadlessWire;
import p.studio.core.project.ProjectAccessRegistry;

public final class McpExecutionLogs {
    private McpExecutionLogs() {}

    public static Map<String, Function<JsonNode, McpToolResult>> handlers(
            ProjectAccessRegistry projects, ObjectMapper mapper) {
        return Map.of(
                "studio_execution_logs",
                args -> {
                    var session =
                            projects.requireExecution(
                                    Path.of(args.path("projectRoot").textValue()));
                    var severities = new HashSet<ExecutionLogSeverity>();
                    args.path("severities")
                            .forEach(level ->
                                    severities.add(
                                            ExecutionLogSeverity.valueOf(level.textValue())));
                    var sources = new HashSet<String>();
                    args.path("sources").forEach(source -> sources.add(source.textValue()));
                    var query =
                            new ExecutionLogQuery(
                                    args.path("afterSequence").longValue(),
                                    args.path("limit").asInt(64),
                                    severities,
                                    sources,
                                    args.path("text").textValue(),
                                    properties(args),
                                    args.path("name").textValue());
                    try {
                        return McpToolResult.success(
                                mapper, (ObjectNode) mapper.readTree(session.exportLogs(query)));
                    } catch (JsonProcessingException e) {
                        throw new IllegalStateException("Cannot decode Studio log projection", e);
                    }
                });
    }

    private static Map<String, LogValue> properties(JsonNode arguments) {
        if (!arguments.has("properties")) return Map.of();
        try {
            return HeadlessWire.properties(arguments.get("properties"));
        } catch (AutomationException invalid) {
            throw new IllegalArgumentException("Invalid typed log property predicate", invalid);
        }
    }
}
