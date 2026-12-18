package p.studio.app.runtime.studio;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import p.studio.api.execution.RuntimeDiagnostic;

/** Validates the bounded fault envelope before publishing neutral values. */
final class StudioFaults {
    private static final ObjectMapper JSON =
            new ObjectMapper(
                    JsonFactory.builder()
                            .streamReadConstraints(
                                    StreamReadConstraints.builder()
                                            .maxNestingDepth(32)
                                            .maxStringLength(8192)
                                            .maxNumberLength(20)
                                            .build())
                            .build());

    private StudioFaults() {}

    static RuntimeDiagnostic decode(byte[] bytes, byte[] session, String program)
            throws IOException {
        return decode(bytes, session, program, false);
    }

    static RuntimeDiagnostic decodeHost(byte[] bytes, byte[] session, String program)
            throws IOException {
        return decode(bytes, session, program, true);
    }

    private static RuntimeDiagnostic decode(
            byte[] bytes, byte[] session, String program, boolean host) throws IOException {
        if (bytes.length > StudioWire.CONTROL_LIMIT) throw invalid("Fault exceeds control limit");
        try {
            JsonNode root;
            try (var parser = JSON.createParser(bytes)) {
                root = JSON.readTree(parser);
                if (parser.nextToken() != null) throw invalid("Trailing fault content");
            }
            if (root == null
                    || !root.isObject()
                    || !root.path("schemaVersion").isIntegralNumber()
                    || !root.path("schemaVersion").canConvertToInt()
                    || root.path("schemaVersion").intValue() != 1
                    || !root.path("sessionId").isTextual()
                    || !root.path("sessionId").textValue().equals(HexFormat.of().formatHex(session))
                    || !root.path("truncated").isBoolean())
                throw invalid("Invalid fault envelope/session");
            validateStrings(root);
            var digestNode = root.get("programSha256");
            if (digestNode == null || !(digestNode.isNull() || digestNode.isTextual()))
                throw invalid("Invalid fault program identity");
            String digest = digestNode.isNull() ? "" : digestNode.textValue();
            if (!digestNode.isNull()
                    && (!digest.matches("[0-9a-f]{64}") || !digest.equals(program)))
                throw invalid("Fault belongs to another program");
            var tick = root.path("tick");
            if (!tick.isIntegralNumber()
                    || tick.bigIntegerValue().signum() < 0
                    || tick.bigIntegerValue().bitLength() > 64) throw invalid("Invalid fault tick");
            JsonNode fault = root.path("fault");
            String kind = string(fault, "kind"), message = string(fault, "summary");
            if (!(host
                            ? Set.of("load", "host", "transport", "watchdog")
                            : Set.of("vm_trap", "vm_panic", "vm_init"))
                    .contains(kind)) throw invalid("Invalid fault kind");
            if (!fault.has("pc")) throw invalid("Missing fault PC field");
            Long pc = nullableUnsigned(fault.get("pc"), 32), code = null, opcode = null;
            RuntimeDiagnostic.Span span = null;
            if (kind.equals("vm_trap")) {
                var trap = fault.path("trap");
                code = unsigned(trap.path("code"), 32);
                opcode = unsigned(trap.path("opcode"), 16);
                if (trap.has("causeCode")) {
                    long cause = unsigned(trap.get("causeCode"), 16);
                    if (cause == 0 || code != 2 || opcode != 6)
                        throw invalid("Invalid explicit trap cause");
                }
                if (!Objects.equals(pc, unsigned(trap.path("pc"), 32)))
                    throw invalid("Inconsistent fault PC");
                string(trap, "message");
                var location = trap.get("span");
                if (location == null || !(location.isObject() || location.isNull()))
                    throw invalid("Invalid fault span");
                if (!location.isNull())
                    span =
                            new RuntimeDiagnostic.Span(
                                    unsigned(location.path("file_id"), 32),
                                    unsigned(location.path("start"), 32),
                                    unsigned(location.path("end"), 32));
                if (digest.isEmpty()) throw invalid("Executed trap has no program identity");
            } else if (kind.equals("vm_init")) {
                if (pc != null || !fault.path("initError").isObject())
                    throw invalid("Invalid initialization fault");
            } else if (kind.equals("vm_panic")) string(fault, "message");
            else if (pc != null || !digest.isEmpty())
                throw invalid("Host error cannot claim VM execution identity/location");
            Map<String, Object> facts =
                    JSON.convertValue(fault, new TypeReference<Map<String, Object>>() {});
            facts.put("tick", tick.bigIntegerValue().toString());
            if (!host && root.has("finalLogSequence")) {
                var watermark = root.get("finalLogSequence");
                if (!watermark.isNull()
                        && (!watermark.isIntegralNumber()
                                || watermark.bigIntegerValue().signum() < 0
                                || watermark.bigIntegerValue().bitLength() > 64))
                    throw invalid("Invalid fault log watermark");
                facts.put(
                        "finalLogSequence",
                        watermark.isNull() ? "" : watermark.bigIntegerValue().toString());
            }
            return new RuntimeDiagnostic(
                    HexFormat.of().formatHex(session),
                    digest,
                    kind,
                    message,
                    pc,
                    code,
                    opcode,
                    span,
                    root.path("truncated").booleanValue(),
                    facts);
        } catch (IllegalArgumentException failure) {
            throw new IOException("Invalid Studio fault facts", failure);
        }
    }

    private static void validateStrings(JsonNode node) throws IOException {
        if (node.isTextual() && node.textValue().getBytes(StandardCharsets.UTF_8).length > 8192)
            throw invalid("Oversized diagnostic string");
        for (var child : node) validateStrings(child);
    }

    private static String string(JsonNode node, String key) throws IOException {
        var v = node.get(key);
        if (v == null || !v.isTextual() || v.textValue().isBlank())
            throw invalid("Invalid fault " + key);
        if (v.textValue().getBytes(StandardCharsets.UTF_8).length > 8192)
            throw invalid("Oversized fault " + key);
        return v.textValue();
    }

    private static long unsigned(JsonNode v, int bits) throws IOException {
        if (v == null
                || !v.isIntegralNumber()
                || !v.canConvertToLong()
                || v.longValue() < 0
                || v.bigIntegerValue().bitLength() > bits)
            throw invalid("Invalid unsigned fault field");
        return v.longValue();
    }

    private static Long nullableUnsigned(JsonNode v, int bits) throws IOException {
        return v == null || v.isNull() ? null : unsigned(v, bits);
    }

    private static IOException invalid(String message) {
        return new IOException(message);
    }
}
