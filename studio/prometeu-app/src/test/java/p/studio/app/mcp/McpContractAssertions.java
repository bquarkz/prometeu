package p.studio.app.mcp;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;

/** Validate actual connector output with the same packaged contract as discovery. */
public final class McpContractAssertions {
    private McpContractAssertions() {}

    public static void assertValidResult(McpToolCatalog catalog, String tool, JsonNode result) {
        assertDoesNotThrow(
                () ->
                        ContractSchema.validate(
                                catalog.definition(tool).required("outputSchema"),
                                result.required("structuredContent")),
                tool);
        assertEquals(
                result.required("structuredContent").toString(),
                result.path("content").get(0).path("text").asText());
    }
}
