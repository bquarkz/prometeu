package p.packer.messages.assets;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One bank-local editorial key and its dense SBNK descriptor index in this composition. */
public record SoundSampleLayout(String id, String publicName, int index, JsonNode sample) {
    public boolean included() {
        return index >= 0;
    }

    public static List<SoundSampleLayout> published(JsonNode composition) {
        return read(composition).stream().filter(SoundSampleLayout::included).toList();
    }

    public static int metadataBytes(int nameBytes, int publishedSamples) {
        return Math.addExact(48 + nameBytes, Math.multiplyExact(publishedSamples, 40));
    }

    public static List<SoundSampleLayout> read(JsonNode composition) {
        if (composition == null || !composition.isObject())
            throw new IllegalArgumentException("Expected a sound composition");
        var samples = composition.path("samples");
        if (!samples.isArray() || samples.size() > 65536)
            throw new IllegalArgumentException("Invalid SoundBank sample list");
        var result = new ArrayList<SoundSampleLayout>(samples.size());
        var ids = new HashSet<String>();
        var names = new HashSet<String>();
        var occurrences = new HashMap<String, Integer>();
        int nextIndex = 0;
        for (var sample : samples) {
            if (!sample.isObject()) throw new IllegalArgumentException("Invalid sound sample");
            String id;
            if (sample.has("sample_id")) {
                id = sample.path("sample_id").textValue();
                if (id == null || id.isBlank())
                    throw new IllegalArgumentException("Invalid sample_id: " + id);
            } else {
                // Older banks have only a source reference. Preserve their sound order and derive a
                // portable key.
                String origin =
                        sample.has("source_id")
                                ? sample.path("source_id").asText()
                                : sample.path("file").asText();
                int occurrence = occurrences.merge(origin, 1, Integer::sum);
                id =
                        "s_"
                                + UUID.nameUUIDFromBytes(
                                                (origin + "#" + occurrence)
                                                        .getBytes(StandardCharsets.UTF_8))
                                        .toString()
                                        .replace("-", "");
            }
            if (!ids.add(id)) throw new IllegalArgumentException("Duplicate sample_id: " + id);
            String name = sample.has("public_name") ? sample.get("public_name").textValue() : id;
            if (!BankMemberName.valid(name))
                throw new IllegalArgumentException("Invalid sound public_name: " + name);
            if (!names.add(name))
                throw new IllegalArgumentException("Duplicate sound public_name: " + name);
            var included = sample.get("included");
            if (included != null && !included.isBoolean())
                throw new IllegalArgumentException("Invalid sample inclusion");
            result.add(
                    new SoundSampleLayout(
                            id,
                            name,
                            included == null || included.booleanValue() ? nextIndex++ : -1,
                            sample));
        }
        return List.copyOf(result);
    }
}
