package p.packer.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** The position of an artifact identity in the ledger is its permanent bank-local glyph ID. */
final class GlyphSlotAllocation {
    private final Map<String, Integer> slots = new LinkedHashMap<>();
    private final int capacity;

    private GlyphSlotAllocation(int capacity) {
        this.capacity = capacity;
    }

    static GlyphSlotAllocation read(JsonNode manifest) {
        if (!"glyph_bank".equals(manifest.path("type").asText())) {
            throw new IllegalArgumentException("Only a GlyphBank can declare a glyph allocation");
        }
        int capacity = 65536;
        var allocation = new GlyphSlotAllocation(capacity);
        var ledger = manifest.path("glyph_slots");
        if (!ledger.isArray()) {
            throw new IllegalArgumentException("glyph_slots must be an array");
        }
        for (JsonNode value : ledger) {
            String id = value.textValue();
            if (id == null
                    || id.isBlank()
                    || !id.equals(id.trim())
                    || allocation.slots.containsKey(id)) {
                throw new IllegalArgumentException(
                        "glyph_slots requires unique, non-blank artifact identities without surrounding spaces");
            }
            allocation.slots.put(id, allocation.slots.size());
        }
        if (!manifest.path("artifacts").isArray()) {
            throw new IllegalArgumentException("Allocated GlyphBank requires an artifacts array");
        }
        if (manifest.path("artifacts").size() > capacity)
            throw new IllegalArgumentException("Active glyphs exceed bank capacity " + capacity);
        var active = new HashSet<String>();
        var paths = new HashSet<String>();
        for (var artifact : manifest.path("artifacts")) {
            String id = artifact.path("artifact_id").asText();
            var index = artifact.path("index");
            if (!active.add(id)
                    || !paths.add(artifact.path("file").asText())
                    || !index.isInt()
                    || !Integer.valueOf(index.intValue()).equals(allocation.slots.get(id))) {
                throw new IllegalArgumentException(
                        "Active glyph does not match its allocated slot: " + id);
            }
        }
        return allocation;
    }

    String add(String proposedId) {
        int next = slots.size();
        String id = proposedId;
        // A path may be imported again after deletion. Its retired identity stays in the ledger.
        for (int salt = 0; slots.containsKey(id); salt++) {
            id =
                    "art-"
                            + UUID.nameUUIDFromBytes(
                                    (proposedId + ":" + next + ":" + salt)
                                            .getBytes(StandardCharsets.UTF_8));
        }
        slots.put(id, next);
        return id;
    }

    int index(String id) {
        return slots.get(id);
    }

    void writeTo(ObjectNode manifest) {
        if (manifest.path("artifacts").size() > capacity)
            throw new IllegalArgumentException("Active glyphs exceed bank capacity " + capacity);
        var ledger = manifest.putArray("glyph_slots");
        slots.keySet().forEach(ledger::add);
    }
}
