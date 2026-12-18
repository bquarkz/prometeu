package p.packer.messages.assets;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Stable authoring identities and their indices in this publication. */
public record PublishedBankMembers(List<Member> rows) {
    public record Member(String route, String id, int index, String label, List<String> aliases) {}

    public static PublishedBankMembers read(ObjectMapper mapper, Path root, JsonNode manifest)
            throws IOException {
        var rows = new ArrayList<Member>();
        switch (manifest.path("type").asText()) {
            case "sound_bank" -> {
                var files = manifest.path("artifacts");
                if (files.isMissingNode() || files.isArray() && files.isEmpty()) break;
                if (!files.isArray() || files.size() != 1)
                    throw new IllegalArgumentException("Expected one sound composition at " + root);
                var name = files.get(0).path("file").textValue();
                if (name == null || name.isBlank() || Path.of(name).isAbsolute())
                    throw new IllegalArgumentException("Invalid sound composition at " + root);
                var file = root.resolve(name).toRealPath();
                if (!file.startsWith(root.toRealPath()))
                    throw new IllegalArgumentException("Sound composition escapes " + root);
                for (var sample : SoundSampleLayout.published(mapper.readTree(file.toFile())))
                    rows.add(
                            new Member(
                                    "sound",
                                    sample.id(),
                                    sample.index(),
                                    sample.publicName(),
                                    List.of(sample.publicName())));
            }
            case "glyph_bank" -> {
                var aliases = manifest.path("public_members");
                if (!aliases.isMissingNode() && !aliases.isObject())
                    throw new IllegalArgumentException("Expected public_members at " + root);
                for (var kind : aliases.properties())
                    if (!List.of("tile", "palette").contains(kind.getKey()))
                        throw new IllegalArgumentException(
                                "Unknown member kind " + kind.getKey() + " at " + root);
                glyphs(
                        rows,
                        "tile",
                        manifest.path("artifacts"),
                        "artifact_id",
                        aliases.path("tile"));
                glyphs(
                        rows,
                        "palette",
                        manifest.at("/output/pipeline/palettes"),
                        "palette_id",
                        aliases.path("palette"));
            }
        }
        return new PublishedBankMembers(List.copyOf(rows));
    }

    private static void glyphs(
            List<Member> rows, String route, JsonNode entries, String idField, JsonNode aliases) {
        if (!aliases.isMissingNode() && !aliases.isObject())
            throw new IllegalArgumentException("Expected aliases for " + route);
        var names = new HashMap<String, List<String>>();
        for (var entry : aliases.properties()) {
            var id = entry.getValue().textValue();
            if (!BankMemberName.valid(entry.getKey()) || id == null || id.isBlank())
                throw new IllegalArgumentException("Invalid " + route + " alias " + entry.getKey());
            names.computeIfAbsent(id, ignored -> new ArrayList<>()).add(entry.getKey());
        }
        var order =
                PublishedBankOrder.from(
                        entries,
                        row -> row.path("index").asInt(),
                        row -> row.path(idField).textValue());
        for (var row : order.rows()) {
            var id = row.path(idField).textValue();
            if (id == null) continue;
            var publicNames = names.getOrDefault(id, List.of());
            var label =
                    publicNames.isEmpty()
                            ? (route.equals("tile") ? "Tile " + row.path("index").asInt() : id)
                            : publicNames.getFirst();
            rows.add(new Member(route, id, order.byId().get(id), label, List.copyOf(publicNames)));
        }
    }
}
