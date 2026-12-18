package p.studio.app.mcp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.Test;
import p.studio.api.automation.*;

class McpContractTest {
    final ObjectMapper mapper = new ObjectMapper();
    final McpToolCatalog catalog = new McpToolCatalog(mapper);

    @Test
    void languageOperationsExposeAndEnforceTheirRequiredParameters() {
        var required =
                Map.ofEntries(
                        Map.entry("readExternalSource", List.of("uri")),
                        Map.entry("diagnostics", List.of("uri")),
                        Map.entry("completion", List.of("uri", "position")),
                        Map.entry("hover", List.of("uri", "position")),
                        Map.entry("signatureHelp", List.of("uri", "position")),
                        Map.entry("definition", List.of("uri", "position")),
                        Map.entry("references", List.of("uri", "position")),
                        Map.entry("documentSymbols", List.of("uri")),
                        Map.entry("workspaceSymbols", List.<String>of()),
                        Map.entry("prepareRename", List.of("uri", "position")),
                        Map.entry("rename", List.of("uri", "position", "newName")),
                        Map.entry("codeActions", List.of("uri", "range")),
                        Map.entry("formatting", List.of("uri")),
                        Map.entry("documentLinks", List.of("uri")),
                        Map.entry("foldingRanges", List.of("uri")),
                        Map.entry("selectionRanges", List.of("uri", "positions")),
                        Map.entry("prepareCallHierarchy", List.of("uri", "position")),
                        Map.entry("incomingCalls", List.of("itemId")),
                        Map.entry("outgoingCalls", List.of("itemId")),
                        Map.entry("semanticTokens", List.of("uri")));
        var advertised = new HashSet<String>();
        var descriptor = catalog.descriptor("studio_language_query");
        descriptor
                .path("inputSchema")
                .path("properties")
                .path("operation")
                .path("enum")
                .forEach(value -> assertTrue(advertised.add(value.asText())));
        assertEquals(required.keySet(), advertised);
        var discovery = catalog.languageQueryDescription();
        assertEquals(required.size(), discovery.path("operations").size());
        var described = new HashSet<String>();
        for (var operation : discovery.path("operations")) {
            String name = operation.path("operation").asText();
            assertTrue(described.add(name), name);
            assertEquals(
                    mapper.valueToTree(required.get(name)),
                    operation.path("requiredParameters"),
                    name);
            assertFalse(operation.path("description").asText().isBlank(), name);
            var args = languageArguments(name);
            var parameters = args.putObject("parameters");
            var values = languageParameters();
            required.get(name).forEach(key -> parameters.set(key, values.get(key)));
            catalog.validateArguments("studio_language_query", args);
            ContractSchema.validate(discovery.path("parametersSchema"), parameters);
            ContractSchema.validate(operation.path("parametersSchema"), parameters);
            for (String key : required.get(name)) {
                var missing = args.deepCopy();
                ((ObjectNode) missing.get("parameters")).remove(key);
                assertThrows(
                        IllegalArgumentException.class,
                        () -> catalog.validateArguments("studio_language_query", missing),
                        name + ": " + key);
            }
            // Existing clients may include known parameters unused by this operation.
            args.set("parameters", values);
            catalog.validateArguments("studio_language_query", args);
        }
        assertEquals(advertised, described);
        assertEquals("callHierarchy", capability(discovery, "prepareCallHierarchy"));
        assertEquals("callHierarchy", capability(discovery, "incomingCalls"));
        assertEquals("callHierarchy", capability(discovery, "outgoingCalls"));
        assertEquals("rename", capability(discovery, "prepareRename"));
        assertEquals("rename", capability(discovery, "rename"));
        // Returned metadata must not expose mutable canonical catalog nodes.
        ((ObjectNode) discovery.path("parametersSchema")).removeAll();
        assertTrue(catalog.languageQueryDescription().path("parametersSchema").has("properties"));
    }

    private String capability(JsonNode discovery, String operation) {
        for (var entry : discovery.path("operations"))
            if (entry.path("operation").asText().equals(operation))
                return entry.path("capability").asText();
        throw new AssertionError(operation);
    }

    private ObjectNode languageArguments(String operation) {
        return mapper.createObjectNode()
                .put("projectRoot", "/project")
                .put("taskId", "task")
                .put("operation", operation);
    }

    private ObjectNode languageParameters() {
        return mapper.valueToTree(
                Map.of(
                        "uri",
                        "file:///project/src/main.pbs",
                        "position",
                        Map.of("line", 0, "character", 4),
                        "range",
                        Map.of(
                                "start",
                                Map.of("line", 0, "character", 0),
                                "end",
                                Map.of("line", 0, "character", 4)),
                        "positions",
                        List.of(Map.of("line", 0, "character", 4)),
                        "newName",
                        "renamed",
                        "itemId",
                        "opaque-id",
                        "query",
                        "helper",
                        "includeDeclaration",
                        false));
    }

    @Test
    void languageSchemaRejectsUnsupportedOperationsAndInvalidStructures() {
        var args = languageArguments("selectionRanges");
        args.set("parameters", languageParameters());
        var parameters = (ObjectNode) args.get("parameters");
        parameters.putArray("positions");
        assertThrows(
                IllegalArgumentException.class,
                () -> catalog.validateArguments("studio_language_query", args));
        // Empty positions unrelated to workspaceSymbols were previously tolerated.
        args.put("operation", "workspaceSymbols");
        catalog.validateArguments("studio_language_query", args);
        for (String operation :
                List.of("callHierarchy", "typeHierarchy", "prepareTypeHierarchy", "unknown")) {
            args.put("operation", operation);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> catalog.validateArguments("studio_language_query", args),
                    operation);
        }
        args.put("operation", "hover");
        args.set("parameters", languageParameters());
        var position = (ObjectNode) args.path("parameters").path("position");
        for (String coordinate : List.of("line", "character")) {
            position.put(coordinate, -1);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> catalog.validateArguments("studio_language_query", args));
            position.put(coordinate, 0.5);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> catalog.validateArguments("studio_language_query", args));
            position.put(coordinate, "0");
            assertThrows(
                    IllegalArgumentException.class,
                    () -> catalog.validateArguments("studio_language_query", args));
            position.put(coordinate, 0);
        }
        ((ObjectNode) args.get("parameters")).put("unexpected", true);
        assertThrows(
                IllegalArgumentException.class,
                () -> catalog.validateArguments("studio_language_query", args));
    }

    @Test
    void everyToolHasValidExampleAuthorityAndResultEnvelope() {
        assertEquals(50, catalog.names().size());
        for (var name : catalog.names()) {
            var definition = catalog.definition(name);
            assertDoesNotThrow(
                    () -> catalog.validateArguments(name, definition.get("exampleArguments")),
                    name + " arguments");
            var result = McpToolResult.success(mapper, (ObjectNode) definition.get("exampleValue"));
            assertDoesNotThrow(
                    () ->
                            ContractSchema.validate(
                                    definition.get("outputSchema"),
                                    result.wire().get("structuredContent")),
                    name + " success envelope");
            var failure =
                    McpToolResult.failure(
                            mapper,
                            new AutomationFailure(AutomationFailure.Code.INVALID_TASK, "Revoked"));
            assertDoesNotThrow(
                    () ->
                            ContractSchema.validate(
                                    definition.get("outputSchema"),
                                    failure.wire().get("structuredContent")),
                    name + " failure envelope");
            assertTrue(
                    Set.of("authenticated", "granted", "task")
                            .contains(definition.get("authority").asText()));
            assertEquals(
                    definition.get("authority").asText().equals("task"),
                    definition.get("inputSchema").get("properties").has("taskId"));
            assertFalse(catalog.descriptor(name).has("exampleArguments"));
        }
    }

    @Test
    void failureSchemasPreserveRuntimeDetailsWithoutAllowingUnknownEnvelopeFields() {
        var details =
                Map.<String, Object>of(
                        "code",
                        "InvalidProgram",
                        "details",
                        Map.of(
                                "reason",
                                "LifecycleSignature",
                                "offset",
                                123,
                                "context",
                                List.of("boot", "verification")));
        var failure =
                new AutomationFailure(
                        AutomationFailure.Code.RUNTIME_INCOMPATIBLE, "Rejected", details);
        for (var name : catalog.names()) {
            var wire = McpToolResult.failure(mapper, failure).wire();
            ObjectNode envelope = (ObjectNode) wire.get("structuredContent");
            var schema = catalog.definition(name).get("outputSchema");
            assertDoesNotThrow(
                    () -> ContractSchema.validate(schema, envelope), name + " runtime details");
            assertEquals(
                    mapper.valueToTree(details), envelope.path("error").path("runtimeError"), name);
            assertEquals(
                    envelope.toString(), wire.path("content").get(0).path("text").asText(), name);
            assertTrue(wire.path("isError").asBoolean(), name);

            ObjectNode error = (ObjectNode) envelope.get("error");
            error.put("runtimeError", "invalid");
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ContractSchema.validate(schema, envelope),
                    name);
            error.set("runtimeError", mapper.createObjectNode());
            error.put("unexpected", true);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ContractSchema.validate(schema, envelope),
                    name);
            error.remove("unexpected");
            envelope.put("unexpected", true);
            assertThrows(
                    IllegalArgumentException.class,
                    () -> ContractSchema.validate(schema, envelope),
                    name);
        }
    }

    @Test
    void missingRootTaskUnexpectedFieldsAndWrongTypesAreRejected() {
        for (var name : catalog.names()) {
            ObjectNode sample = catalog.definition(name).get("exampleArguments").deepCopy();
            sample.remove("projectRoot");
            assertThrows(
                    IllegalArgumentException.class, () -> catalog.validateArguments(name, sample));
            sample.put("projectRoot", "relative/root");
            assertThrows(
                    IllegalArgumentException.class, () -> catalog.validateArguments(name, sample));
            sample.put("projectRoot", "/project").put("shell", "forbidden");
            assertThrows(
                    IllegalArgumentException.class, () -> catalog.validateArguments(name, sample));
            sample.remove("shell");
            sample.put("projectRoot", 12);
            assertThrows(
                    IllegalArgumentException.class, () -> catalog.validateArguments(name, sample));
            if (sample.has("taskId")) {
                sample.put("projectRoot", "/project").remove("taskId");
                assertThrows(
                        IllegalArgumentException.class,
                        () -> catalog.validateArguments(name, sample));
            }
        }
    }

    @Test
    void lookupIsExclusiveAndFrameInputAndPaginationAreBounded() {
        ObjectNode lookup =
                catalog.definition("studio_operation_get").get("exampleArguments").deepCopy();
        lookup.put("clientRequestId", "request");
        assertThrows(
                IllegalArgumentException.class,
                () -> catalog.validateArguments("studio_operation_get", lookup));
        lookup.remove(List.of("clientRequestId", "operationId"));
        assertThrows(
                IllegalArgumentException.class,
                () -> catalog.validateArguments("studio_operation_get", lookup));
        lookup.put("clientRequestId", "request");
        catalog.validateArguments("studio_operation_get", lookup);
        ObjectNode advance =
                catalog.definition("studio_headless_advance").get("exampleArguments").deepCopy();
        advance.put("frames", -1);
        assertThrows(
                IllegalArgumentException.class,
                () -> catalog.validateArguments("studio_headless_advance", advance));
        advance.put("frames", 1.5);
        assertThrows(
                IllegalArgumentException.class,
                () -> catalog.validateArguments("studio_headless_advance", advance));
        ObjectNode reference =
                catalog.definition("studio_reference_read").get("exampleArguments").deepCopy();
        reference.put("limit", 0);
        assertThrows(
                IllegalArgumentException.class,
                () -> catalog.validateArguments("studio_reference_read", reference));
        ObjectNode input =
                catalog.definition("studio_headless_set_input").get("exampleArguments").deepCopy();
        ((ObjectNode) input.get("input")).put("touchX", Long.MAX_VALUE);
        assertThrows(
                IllegalArgumentException.class,
                () -> catalog.validateArguments("studio_headless_set_input", input));
    }

    @Test
    void imageBytesAndMetadataArePreservedWithoutFileTransport() throws Exception {
        byte[] png =
                Base64.getDecoder()
                        .decode(
                                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a9l0AAAAASUVORK5CYII=");
        var capture = new CanonicalCapture("session", "build", 123, 7, 1, 1, 1, png);
        var wire = McpToolResult.capture(mapper, capture, true).wire();
        assertArrayEquals(
                png, Base64.getDecoder().decode(wire.get("content").get(1).get("data").asText()));
        assertEquals("image/png", wire.get("content").get(1).get("mimeType").asText());
        assertEquals(
                wire.get("structuredContent").toString(),
                wire.get("content").get(0).get("text").asText());
        var value = wire.get("structuredContent").get("value");
        assertEquals(123, value.get("logicalFrameIndex").asLong());
        assertEquals(7, value.get("frameId").asLong());
        assertTrue(value.get("stale").asBoolean());
        assertEquals("RGBA8888", value.get("pixelFormat").asText());
    }

    @Test
    void unavailableHandlersAreNotAdvertisedOrInvoked() {
        var registry = new McpToolRegistry(catalog, mapper, Map.of());
        assertTrue(registry.descriptors().isEmpty());
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        registry.call(
                                "studio_project_context",
                                catalog.definition("studio_project_context")
                                        .get("exampleArguments")));
    }

    @Test
    void neutralLookupProgressAndReferencesDoNotInventUnknownValues() {
        assertThrows(IllegalArgumentException.class, () -> new OperationLookup(null, null));
        assertThrows(IllegalArgumentException.class, () -> new OperationLookup("id", "request"));
        assertThrows(IllegalArgumentException.class, () -> new TrackedOperation.Progress(4L, 5L));
        assertNull(new TrackedOperation.Progress(null, null).completedFrames());
        assertFalse(ProjectKnowledge.Version.unknown().known());
        assertNull(ProjectKnowledge.Version.unknown().value());
        assertEquals(1, new ProjectKnowledge.ReferencePage("unicode", 0, 2, 1, "🎮").nextOffset());
        assertThrows(
                IllegalArgumentException.class,
                () -> new ProjectKnowledge.ReferencePage("invalid", 0, 1, 1, "ab"));
    }
}
