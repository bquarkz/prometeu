package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;

/** Adds a small editable data scenario to a disposable copy of Pong. */
public final class DataProbeFixture {
    private DataProbeFixture() {}

    public static void copyTo(Path root) throws Exception {
        Files.deleteIfExists(root.resolve("src/main.pbs"));
        Files.deleteIfExists(root.resolve("src/mod.barrel"));
        GameProjectFixture.copy(GameProjectFixture.sample("pong"), root);
        var loader = DataProbeFixture.class.getResource("/probes/data");
        Path probe = Path.of(Objects.requireNonNull(loader).toURI());
        for (String name :
                List.of(
                        "assets/data/enemies/octorok/asset.json",
                        "assets/data/turtle/asset.json",
                        "scenes/Exemplo.json")) {
            Path target = root.resolve(name);
            Files.createDirectories(target.getParent());
            Files.copy(probe.resolve(name), target, StandardCopyOption.REPLACE_EXISTING);
        }
        Path module = Files.createDirectories(root.resolve("src/enemy"));
        Files.copy(
                probe.resolve("enemy.pbs"),
                module.resolve("main.pbs"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(
                module.resolve("mod.barrel"),
                "pub struct EnemyBehaviour;\npub rom EnemyBehaviourDef;\npub rom EnemyDef;\n");
        var json = new ObjectMapper();
        var indexPath = root.resolve("assets/.prometeu/index.json");
        var index = (ObjectNode) json.readTree(indexPath.toFile());
        int id = index.path("next_asset_id").asInt();
        var assets = index.withArray("assets");
        for (String name : List.of("enemies/octorok", "turtle")) {
            String assetRoot = "data/" + name;
            var manifest =
                    json.readTree(
                            root.resolve("assets")
                                    .resolve(assetRoot)
                                    .resolve("asset.json")
                                    .toFile());
            assets.addObject()
                    .put("asset_id", id++)
                    .put("asset_uuid", manifest.path("asset_uuid").asText())
                    .put("root", assetRoot)
                    .put("included_in_build", true);
        }
        index.put("next_asset_id", id);
        json.writeValue(indexPath.toFile(), index);
        Files.writeString(
                root.resolve("scenes/.play.json"),
                "{\"scenes\":[{\"name\":\"Pong\",\"loaded\":true},{\"name\":\"Exemplo\",\"loaded\":true}]}");
    }
}
