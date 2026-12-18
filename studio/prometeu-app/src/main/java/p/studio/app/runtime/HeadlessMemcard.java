package p.studio.app.runtime;

import static p.studio.app.runtime.HeadlessWire.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.*;
import java.util.*;

/** Projection of the provider's 1.1 extension; no storage or recovery policy. */
final class HeadlessMemcard {
    private HeadlessMemcard() {}

    static void fields(JsonNode node, Set<String> allowed) {
        if (!node.isObject()) throw new IllegalArgumentException("Expected options object");
        node.fieldNames()
                .forEachRemaining(key -> {
                    if (!allowed.contains(key))
                        throw new IllegalArgumentException("Unknown option: " + key);
                });
    }

    static ObjectNode boot(ObjectMapper mapper, Path cartridge, JsonNode options) {
        fields(options, Set.of("memcard", "memcardChoice"));
        var result = mapper.createObjectNode().put("path", cartridge.toString());
        if (options.has("memcardChoice")) {
            String choice = options.path("memcardChoice").asText("");
            if (!Set.of("persistent", "memory_fresh", "memory_existing").contains(choice))
                throw new IllegalArgumentException("Invalid memcardChoice");
            result.put("memcardChoice", choice);
        }
        return result;
    }

    static JsonNode mount(ObjectMapper mapper, Path project, JsonNode input) throws IOException {
        return mount(mapper, project, input, project.resolve(".studio/memcard.pmc"));
    }

    static JsonNode mount(ObjectMapper mapper, Path project, JsonNode input, Path selectedImage)
            throws IOException {
        fields(input, Set.of("path", "action", "access"));
        String action = input.path("action").asText(""), access = input.path("access").asText("");
        if (!Set.of("open", "create").contains(action)
                || !Set.of("read_write", "read_only").contains(access))
            throw new IllegalArgumentException("Explicit memcard action and access are required");
        Path path;
        if (!input.has("path")) {
            path = selectedImage;
            if (action.equals("create") && path.equals(project.resolve(".studio/memcard.pmc")))
                Files.createDirectories(path.getParent());
        } else {
            if (!input.path("path").isTextual() || input.path("path").textValue().isBlank())
                throw new IllegalArgumentException("Invalid memcard path");
            path = project.resolve(input.path("path").textValue());
        }
        return mapper.createObjectNode()
                .put("path", path.toAbsolutePath().normalize().toString())
                .put("action", action)
                .put("access", access);
    }

    static JsonNode teardown(ObjectMapper mapper, Map<String, Object> options) {
        JsonNode node = mapper.valueToTree(options);
        fields(node, Set.of("discardUnsaved", "pendingWrites"));
        if (node.has("discardUnsaved") && !node.path("discardUnsaved").isBoolean())
            throw new IllegalArgumentException("discardUnsaved must be boolean");
        if (node.has("pendingWrites")
                && !Set.of("wait", "cancel").contains(node.path("pendingWrites").asText("")))
            throw new IllegalArgumentException("Invalid pendingWrites");
        return node;
    }

    static void state(JsonNode node) {
        for (var key : List.of("media", "session", "io", "recovery"))
            if (!node.path(key).isObject()) throw invalid("Missing memcard " + key);
        bools(node, "dirty");
        if (!node.path("dirtySlots").isArray() || node.path("dirtySlots").size() > 64)
            throw invalid("Invalid dirty slots");
        var slots = new HashSet<Integer>();
        for (var slot : node.path("dirtySlots")) {
            if (!slot.isIntegralNumber()
                    || !slot.canConvertToInt()
                    || slot.intValue() < 0
                    || slot.intValue() > 63
                    || !slots.add(slot.intValue())) throw invalid("Invalid dirty slot");
        }
        var media = node.path("media");
        nullableText(media, "path");
        nullableText(media, "error");
        nullableText(media, "access");
        nullableText(media, "cardId");
        if (!media.path("cardId").isNull()
                && !media.path("cardId").textValue().matches("[0-9a-f]{32}"))
            throw invalid("Invalid card ID");
        decimal(media, "mountEpoch");
        member(media, "preparation", Set.of("idle", "pending", "ready", "failed"));
        bools(media, "recovered", "degraded", "writeBlocked");
        var session = node.path("session");
        if (!session.has("appId")) throw invalid("Missing memcard appId");
        if (!session.path("appId").isNull()) HeadlessWire.appId(session.path("appId"));
        nullableText(session, "choice");
        nullableText(session, "mode");
        member(
                session,
                "bootPhase",
                Set.of("idle", "loading", "choice_required", "preparing", "running", "failed"));
        bools(session, "bootAttempted", "resident", "actionRequired");
        bools(node.path("io"), "active", "deferred");
        member(
                node.path("io"),
                "phase",
                Set.of("idle", "preparing", "deferred", "queued", "running", "returned"));
        bools(node.path("recovery"), "removalPending", "reconciliationRequired", "restartRequired");
        if (!node.has("request")) throw invalid("Missing memcard request");
        var request = node.path("request");
        if (!request.isNull()) {
            decimal(request, "id");
            member(
                    request,
                    "state",
                    Set.of("pending", "success", "failure", "indeterminate", "memory_only"));
            member(request, "operation", Set.of("commit", "presentation"));
            text(request, "reason");
            nullableText(request, "storageError");
            bools(request, "retained");
            if (!request.has("slot")
                    || (!request.path("slot").isNull() && count(request, "slot") > 63))
                throw invalid("Invalid request slot");
        }
    }

    private static void bools(JsonNode node, String... keys) {
        for (var key : keys)
            if (!node.path(key).isBoolean()) throw invalid("Invalid memcard " + key);
    }

    private static void nullableText(JsonNode node, String key) {
        if (!node.has(key) || !(node.path(key).isNull() || node.path(key).isTextual()))
            throw invalid("Invalid memcard " + key);
    }

    private static void decimal(JsonNode node, String key) {
        if (!text(node, key).matches("0|[1-9][0-9]*")) throw invalid("Invalid memcard " + key);
        if (new BigInteger(node.path(key).textValue()).bitLength() > 64)
            throw invalid("Invalid memcard uint64");
    }

    private static void member(JsonNode node, String key, Set<String> values) {
        if (!values.contains(text(node, key))) throw invalid("Invalid memcard " + key);
    }
}
