package p.studio.app.runtime.studio;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;

class StudioFaultsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] SESSION = HexFormat.of().parseHex("03".repeat(16));
    private static final String PROGRAM = "ab".repeat(32);

    private static byte[] fixture() throws IOException {
        try (var in =
                StudioFaultsTest.class.getResourceAsStream(
                        "/studio-protocol/fixtures/fault.json")) {
            assertNotNull(in);
            return in.readAllBytes();
        }
    }

    @Test
    void sharedRustFixtureKeepsUnsignedPcSpanAndUnicode() throws Exception {
        var fault = StudioFaults.decode(fixture(), SESSION, PROGRAM);
        assertEquals(4294967295L, fault.pc());
        assertEquals(7, fault.span().fileId());
        assertEquals(18, fault.span().start());
        assertTrue(fault.message().contains("ação"));
        assertEquals(PROGRAM, fault.programSha256());
        assertFalse(fault.truncated());
    }

    @Test
    void acceptsOpaqueExplicitCausesAndRejectsMalformedOnes() throws Exception {
        var root = (ObjectNode) JSON.readTree(fixture());
        var trap = (ObjectNode) root.path("fault").path("trap");
        trap.put("code", 2).put("opcode", 6).put("causeCode", 65535).putNull("span");
        var diagnostic = StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM);
        assertEquals(65535, ((Map<?, ?>) diagnostic.facts().get("trap")).get("causeCode"));
        for (int invalid : new int[] {0, 65536, -1}) {
            trap.put("causeCode", invalid);
            assertThrows(
                    IOException.class,
                    () -> StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM));
        }
        trap.put("causeCode", 1).put("code", 3);
        assertThrows(
                IOException.class,
                () -> StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM));
        trap.remove("causeCode");
        assertDoesNotThrow(
                () -> StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM));
    }

    @Test
    void rejectsInvalidIdentityNumericFieldsAndEnvelope() throws Exception {
        for (String field :
                List.of("sessionId", "programSha256", "schemaVersion", "tick", "truncated")) {
            var root = (ObjectNode) JSON.readTree(fixture());
            root.put(field, "invalid");
            assertThrows(
                    IOException.class,
                    () -> StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM),
                    field);
        }
        for (String field : List.of("pc", "code", "opcode")) {
            var root = (ObjectNode) JSON.readTree(fixture());
            ((ObjectNode) root.path("fault").path("trap")).put(field, -1);
            assertThrows(
                    IOException.class,
                    () -> StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM),
                    field);
        }
        var root = (ObjectNode) JSON.readTree(fixture());
        ((ObjectNode) root.path("fault").path("trap").path("span")).put("end", 1);
        assertThrows(
                IOException.class,
                () -> StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM));
        assertThrows(
                IOException.class, () -> StudioFaults.decode(new byte[65537], SESSION, PROGRAM));
        assertThrows(
                IOException.class,
                () ->
                        StudioFaults.decode(
                                (new String(fixture(), StandardCharsets.UTF_8) + " {}")
                                        .getBytes(StandardCharsets.UTF_8),
                                SESSION,
                                PROGRAM));
        assertThrows(
                IOException.class,
                () -> StudioFaults.decode(new byte[] {(byte) 0xff}, SESSION, PROGRAM));
    }

    @Test
    void initFailureHasNoFabricatedPcOrProgramAndLimitsAreEnforced() throws Exception {
        var root = (ObjectNode) JSON.readTree(fixture());
        root.putNull("programSha256");
        root.put("truncated", true);
        root.set(
                "fault",
                JSON.readTree(
                        "{\"kind\":\"vm_init\",\"pc\":null,\"summary\":\"invalid PBX\",\"initError\":{\"code\":\"malformed\"}}"));
        var result = StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM);
        assertNull(result.pc());
        assertNull(result.span());
        assertEquals("", result.programSha256());
        assertTrue(result.truncated());
        ((ObjectNode) root.get("fault")).put("summary", "😀".repeat(2049));
        assertThrows(
                IOException.class,
                () -> StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM));
        ((ObjectNode) root.get("fault")).put("summary", "invalid PBX");
        ((ObjectNode) root.get("fault")).put("pc", 1);
        assertThrows(
                IOException.class,
                () -> StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM));
    }

    @Test
    void hostCategoriesAreStructuredAndCannotClaimAVmPc() throws Exception {
        for (String kind : List.of("load", "host", "transport", "watchdog")) {
            var root = (ObjectNode) JSON.readTree(fixture());
            root.putNull("programSha256");
            root.set(
                    "fault",
                    JSON.createObjectNode()
                            .put("kind", kind)
                            .put("summary", "host failure")
                            .putNull("pc"));
            var fault = StudioFaults.decodeHost(JSON.writeValueAsBytes(root), SESSION, PROGRAM);
            assertEquals(kind, fault.kind());
            assertNull(fault.pc());
            assertNull(fault.span());
            ((ObjectNode) root.get("fault")).put("pc", 5);
            assertThrows(
                    IOException.class,
                    () -> StudioFaults.decodeHost(JSON.writeValueAsBytes(root), SESSION, PROGRAM));
        }
    }

    @Test
    void unsignedSpanFactsArePreservedAndSchemaNumbersCannotWrap() throws Exception {
        var root = (ObjectNode) JSON.readTree(fixture());
        ((ObjectNode) root.path("fault").path("trap").path("span"))
                .put("file_id", 4294967295L)
                .put("start", 4294967294L)
                .put("end", 4294967295L);
        var fault = StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM);
        assertEquals(4294967295L, fault.span().fileId());
        assertEquals(4294967295L, fault.span().end());
        root.put("schemaVersion", 4294967297L);
        assertThrows(
                IOException.class,
                () -> StudioFaults.decode(JSON.writeValueAsBytes(root), SESSION, PROGRAM));
    }
}
