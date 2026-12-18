package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

/** Creates a disposable Pong project and supplies assets used by authoring tests. */
public final class PongAssetFixture {
    private static final ObjectMapper JSON = new ObjectMapper();

    private PongAssetFixture() {}

    public static void copyTo(Path root) throws IOException, URISyntaxException {
        copyResource("fixtures/pong", root);
    }

    public static void withGlyphs(Path root, boolean preloaded)
            throws IOException, URISyntaxException {
        copyTo(root);
        copyResource("fixtures/glyph-input", root);
        copyResource("probes/glyph-on-demand/board", root.resolve("src/board"));
        Path scenePath = root.resolve("scenes/Pong.json");
        var scene = (ObjectNode) JSON.readTree(scenePath.toFile());
        scene.putArray("banks")
                .addObject()
                .put("tilemap_uuid", "1593b109-3cc1-4f20-9b02-d5eedb131186")
                .put("slot", preloaded ? 0 : 1);
        ObjectNode background = null;
        for (var object : scene.withArray("gameObjects")) {
            if (object.path("id").asText().equals("background")) background = (ObjectNode) object;
        }
        if (background == null) throw new IOException("Pong background object is missing");
        background.withArray("behaviours").add("BoardView");
        JSON.writeValue(scenePath.toFile(), scene);
        Path definitionPath = root.resolve("assets/arenas/lab/asset.json");
        var definition = (ObjectNode) JSON.readTree(definitionPath.toFile());
        definition.withObjectProperty("authoring").put("scene", "Pong");
        JSON.writeValue(definitionPath.toFile(), definition);
        if (!preloaded) {
            for (String bank : new String[] {"signals", "board"}) {
                Path manifestPath = root.resolve("assets").resolve(bank).resolve("asset.json");
                var manifest = (ObjectNode) JSON.readTree(manifestPath.toFile());
                manifest.withObjectProperty("preload").put("enabled", false);
                JSON.writeValue(manifestPath.toFile(), manifest);
            }
        }
    }

    public static void copyResource(String name, Path root) throws IOException, URISyntaxException {
        var source =
                Path.of(
                        Objects.requireNonNull(PongAssetFixture.class.getResource("/" + name), name)
                                .toURI());
        try (var files = Files.walk(source)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                var target = root.resolve(source.relativize(file));
                Files.createDirectories(target.getParent());
                Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}
