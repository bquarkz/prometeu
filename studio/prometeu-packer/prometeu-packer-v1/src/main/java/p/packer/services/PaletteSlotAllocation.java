package p.packer.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A suspended identity keeps its slot. A null slot is permanently retired. */
final class PaletteSlotAllocation {
    private final List<String> slots = new ArrayList<>();
    static final int CAPACITY = 64;

    static PaletteSlotAllocation read(JsonNode manifest) {
        var allocation = new PaletteSlotAllocation();
        var ledger = manifest.path("palette_slots");
        if (!ledger.isArray())
            throw new IllegalArgumentException(
                    "palette_slots must be an array of Studio palette identities");
        var seen = new HashSet<String>();
        for (var entry : ledger) {
            String id = entry.textValue();
            if (!entry.isNull() && (id == null || id.isBlank() || !seen.add(id)))
                throw new IllegalArgumentException(
                        "Invalid or duplicate identity in palette_slots");
            allocation.slots.add(id);
        }
        var published = new HashSet<String>();
        for (var row : manifest.path("output").path("pipeline").path("palettes")) {
            int index = row.path("index").asInt(-1);
            String id = row.path("palette_id").textValue();
            if (id == null
                    || index < 0
                    || index >= ledger.size()
                    || !id.equals(allocation.slots.get(index))
                    || !published.add(id))
                throw new IllegalArgumentException(
                        "Published palette identity does not match palette_slots at " + index);
        }
        return allocation;
    }

    void retire(Set<String> ids) {
        for (int i = 0; i < slots.size(); i++) {
            String id = slots.get(i);
            if (id != null && ids.contains(id)) slots.set(i, null);
        }
    }

    String identity(Map<String, Object> palette) {
        if (palette.get("palette_id") instanceof String id && !id.isBlank()) return id;
        // Low-level numeric edits can address an existing reservation.
        if (palette.get("index") instanceof Integer i
                && i >= 0
                && i < slots.size()
                && slots.get(i) != null) return slots.get(i);
        // Numeric callers can append the next authoring slot without supplying a UUID.
        if (palette.get("index") instanceof Integer i && i == slots.size()) {
            String id = "index:" + i;
            if (!slots.contains(id)) return id;
        }
        throw new IllegalArgumentException(
                "A new palette requires a palette_id or the next authoring index");
    }

    int allocate(String id) {
        int index = slots.indexOf(id);
        if (index >= 0) return index;
        slots.add(id);
        return slots.size() - 1;
    }

    void write(ObjectNode manifest) {
        var ledger = manifest.putArray("palette_slots");
        slots.forEach(ledger::add);
    }
}
