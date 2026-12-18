package p.packer.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

final class GlyphGroupFixture {
    static void attach(ObjectMapper json, Path bank, int... rgba) throws Exception {
        Path file = bank.resolve("asset.json");
        var manifest = (ObjectNode) json.readTree(file.toFile());
        var material = json.createObjectNode().put("schema_version", 1);
        material.putArray("palettes");
        var group =
                material.putArray("schemas")
                        .addObject()
                        .put("schema_id", "base")
                        .put("status", "ok")
                        .put("version", 1);
        var colors = group.putObject("material_indices");
        for (int i = 0; i < rgba.length; i++)
            colors.put(
                    String.valueOf(i), "#" + HexFormat.of().withUpperCase().toHexDigits(rgba[i]));
        var bindings = group.putArray("artifact_bindings");
        for (var entry : manifest.path("artifacts")) {
            var tile = (ObjectNode) entry;
            String id = tile.path("artifact_id").asText("test-" + bindings.size());
            String hash =
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(
                                                    Files.readAllBytes(
                                                            bank.resolve(
                                                                    tile.path("file").asText()))));
            tile.put("artifact_id", id).put("fingerprint", hash);
            bindings.addObject().put("artifact_id", id).put("fingerprint", hash);
        }
        json.writeValue(file.toFile(), manifest);
        json.writeValue(bank.resolve("glyph-material.json").toFile(), material);
    }
}
