package p.studio.core.project;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiConsumer;
import p.studio.api.project.SceneTilemap;

/** Deterministic asset identities for tilemaps derived from authored Scenes. */
public final class SceneTilemapCatalog {
    private SceneTilemapCatalog() {}

    public record Asset(String scene, SceneTilemap map, int assetId, String root) {}

    /** Produce virtual snapshot files without writing to the author's project. */
    public static Map<Path, byte[]> snapshotFiles(Path projectRoot, long maxCells) {
        var files = new TreeMap<Path, byte[]>();
        writeSnapshotFiles(projectRoot, maxCells, files::put);
        return Collections.unmodifiableMap(files);
    }

    /** Emit each derived asset separately so staging many scenes does not retain every map. */
    public static void writeSnapshotFiles(
            Path projectRoot, long maxCells, BiConsumer<Path, byte[]> write) {
        writeSnapshotFiles(projectRoot, maxCells, read(projectRoot), write);
    }

    /** Emit tilemaps from the same immutable catalog used by a build's compiler. */
    public static void writeSnapshotFiles(
            Path projectRoot, long maxCells, List<Asset> assets, BiConsumer<Path, byte[]> write) {
        assets = List.copyOf(assets);
        if (assets.isEmpty()) return;
        var registry = projectRoot.resolve("assets/.prometeu/index.json");
        try {
            var tree = ProjectSceneFiles.JSON.readTree(registry.toFile());
            if (!(tree instanceof ObjectNode root)
                    || !(root.get("assets") instanceof ArrayNode rows))
                throw new IllegalArgumentException("Invalid asset registry");
            var existingRoots = new HashSet<String>();
            rows.forEach(row -> existingRoots.add(row.path("root").asText()));
            int lastId = 0;
            for (var asset : assets) {
                if (!existingRoots.add(asset.root())
                        || Files.exists(projectRoot.resolve("assets").resolve(asset.root())))
                    throw new IllegalArgumentException(
                            "Generated tilemap asset path already exists: " + asset.root());
                var layout = SceneTilemapPacking.layout(asset.map(), maxCells).orElseThrow();
                var prepared =
                        SceneTilemapPacking.prepare(asset.map(), layout.cells()).orElseThrow();
                var entry = rows.addObject();
                entry.put("asset_id", asset.assetId());
                entry.put("asset_uuid", asset.map().id().toString());
                entry.put("root", asset.root());
                entry.put("included_in_build", true);
                lastId = asset.assetId();
                var manifest = ProjectSceneFiles.JSON.createObjectNode();
                manifest.put("schema_version", 1);
                manifest.put("asset_uuid", asset.map().id().toString());
                manifest.put("name", asset.map().name());
                manifest.put("type", "scene_bank");
                manifest.putObject("preload").put("enabled", false);
                var output = manifest.putObject("output");
                output.put("format", "SCENE/tilemap_v1");
                output.put("codec", "NONE");
                var request = ProjectSceneFiles.JSON.createObjectNode();
                request.put("schema_version", 1);
                request.put("format", "SCENE/tilemap_v1");
                request.put("version", 1);
                var source = prepared.request().layers().getFirst();
                var layer = request.putArray("layers").addObject();
                layer.put("active", true);
                layer.put("glyph_bank_uuid", source.glyphBankUuid());
                layer.put("tile_size", source.tileSize());
                layer.put("parallax_factor_x", source.parallaxFactorX());
                layer.put("parallax_factor_y", source.parallaxFactorY());
                layer.put("width", source.width());
                layer.put("height", source.height());
                var cells = layer.putArray("tiles");
                for (var cell : source.tiles()) {
                    var data = cells.addObject();
                    data.put("active", cell.active());
                    if (cell.active()) {
                        data.put("artifact_id", cell.artifactId());
                        data.put("palette_ref", cell.paletteRef());
                        data.put("flip_x", cell.flipX());
                        data.put("flip_y", cell.flipY());
                    }
                }
                Path base = Path.of("assets").resolve(asset.root());
                write.accept(
                        base.resolve("asset.json"),
                        ProjectSceneFiles.JSON.writeValueAsBytes(manifest));
                write.accept(
                        base.resolve("scene-bank.pack-request.json"),
                        ProjectSceneFiles.JSON.writeValueAsBytes(request));
            }
            root.put(
                    "next_asset_id",
                    Math.max(root.path("next_asset_id").asLong(1), (long) lastId + 1));
            write.accept(
                    Path.of("assets/.prometeu/index.json"),
                    ProjectSceneFiles.JSON.writeValueAsBytes(root));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Does not alter the project registry or authoring documents. */
    public static List<Asset> read(Path projectRoot) {
        var scenes = new TreeMap<String, List<SceneTilemap>>();
        for (var scene : ProjectSceneFiles.list(projectRoot))
            scenes.put(scene.name(), List.copyOf(scene.authoredTilemaps()));
        return read(projectRoot, scenes);
    }

    /** Build the catalog from captured Scene contents instead of rereading Scene files. */
    public static List<Asset> read(Path projectRoot, Map<String, List<SceneTilemap>> scenes) {
        if (scenes.values().stream().allMatch(List::isEmpty)) return List.of();
        var registry = projectRoot.resolve("assets/.prometeu/index.json");
        var existingIds = new HashSet<Integer>();
        var identities = new HashSet<UUID>();
        long highest = 0;
        if (Files.exists(registry)) {
            try {
                JsonNode root = ProjectSceneFiles.JSON.readTree(registry.toFile());
                if (!root.path("assets").isArray())
                    throw new IllegalArgumentException("Invalid asset registry");
                var nextId = root.path("next_asset_id");
                if (nextId.isIntegralNumber()
                        && nextId.canConvertToLong()
                        && nextId.longValue() > 0) highest = nextId.longValue() - 1;
                for (var entry : root.path("assets")) {
                    var id = entry.path("asset_id");
                    if (!id.isInt() || id.intValue() <= 0 || !existingIds.add(id.intValue()))
                        throw new IllegalArgumentException("Invalid or duplicate asset ID");
                    highest = Math.max(highest, id.intValue());
                    if (entry.path("asset_uuid").isTextual()
                            && !identities.add(
                                    UUID.fromString(entry.path("asset_uuid").textValue())))
                        throw new IllegalArgumentException("Duplicate asset UUID");
                }
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        record Entry(String scene, SceneTilemap map) {}
        var maps = new ArrayList<Entry>();
        for (var scene : scenes.entrySet()) {
            for (var map : scene.getValue()) {
                if (!identities.add(map.id()))
                    throw new IllegalArgumentException(
                            "Duplicate tilemap or asset identity " + map.id());
                if (!map.cells().isEmpty()) maps.add(new Entry(scene.getKey(), map));
            }
        }
        maps.sort(Comparator.comparing(entry -> entry.map().id().toString()));
        var result = new ArrayList<Asset>();
        for (var entry : maps) {
            if (highest >= Integer.MAX_VALUE)
                throw new IllegalArgumentException("Asset IDs exhausted");
            int id = (int) ++highest;
            result.add(
                    new Asset(
                            entry.scene(),
                            entry.map(),
                            id,
                            "__scene_tilemaps/" + entry.map().id()));
        }
        return List.copyOf(result);
    }
}
