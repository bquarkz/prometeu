package p.packer.services;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.messages.*;
import p.packer.repositories.*;
import p.packer.testing.PackerPreflightTestSupport;

/** Producer contract checks only: no runtime executable or runtime decoder. */
final class PackerAssetContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int[] COLORS = {0x123456ff, 0xabcdef80, 0x34567800, 0x876543ff};
    @TempDir Path projectRoot;

    @Test
    void invalidPaletteCannotPublishAnAssetArtifact() throws Exception {
        glyph(7, 8, 1, true);
        registry(7);
        Path manifestPath = asset(7).resolve("asset.json");
        ObjectNode manifest = (ObjectNode) JSON.readTree(manifestPath.toFile());
        ((ObjectNode) manifest.path("output").path("pipeline").path("palettes").get(0))
                .put("index", -1);
        JSON.writeValue(manifestPath.toFile(), manifest);
        final var result =
                PackerPreflightTestSupport.pack(service(), new PackWorkspaceRequest(project()));
        assertEquals(PackerOperationStatus.PARTIAL, result.status());
        assertTrue(result.result().emittedArtifacts().isEmpty());
        assertFalse(Files.exists(projectRoot.resolve("build/assets.pa")));
    }

    @Test
    void rejectsSceneUsingSpriteBank() throws Exception {
        glyph(16909060, 8, 1, true);
        var path = asset(16909060).resolve("asset.json");
        var manifest = (ObjectNode) JSON.readTree(path.toFile());
        ((ObjectNode) manifest.path("output").path("metadata")).put("specialization", "sprite");
        JSON.writeValue(path.toFile(), manifest);
        scene(99);
        registry(99, 16909060);
        var result =
                PackerPreflightTestSupport.pack(service(), new PackWorkspaceRequest(project()));
        assertEquals(PackerOperationStatus.PARTIAL, result.status());
        assertTrue(result.result().emittedArtifacts().isEmpty());
    }

    private void glyph(int id, int tileSize, int palettes, boolean preload) throws Exception {
        ObjectNode manifest = manifest(id, "glyph_bank", "GLYPH/indexed_v1", preload);
        ObjectNode output = (ObjectNode) manifest.path("output");
        output.putObject("metadata")
                .put("tile_size", tileSize + "x" + tileSize)
                .put("specialization", "tilemap");
        ArrayNode table = output.putObject("pipeline").putArray("palettes");
        for (int p = 0; p < palettes; p++) {
            ObjectNode palette = table.addObject().put("index", p);
            ArrayNode colors = palette.putObject("palette").putArray("rgba8888");
            for (int color : COLORS) colors.add(color);
        }
        manifest.putArray("artifacts").addObject().put("file", "tile.png").put("index", 0);
        JSON.writeValue(asset(id).resolve("asset.json").toFile(), manifest);
        BufferedImage image = new BufferedImage(tileSize, tileSize, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < tileSize; y++) {
            for (int x = 0; x < tileSize; x++) {
                int rgba = COLORS[x % 4];
                image.setRGB(x, y, (rgba >>> 8) | (rgba << 24));
            }
        }
        assertTrue(ImageIO.write(image, "png", asset(id).resolve("tile.png").toFile()));
        GlyphGroupFixture.attach(JSON, asset(id), COLORS);
    }

    private void scene(int id) throws Exception {
        JSON.writeValue(
                asset(id).resolve("asset.json").toFile(),
                manifest(id, "scene_bank", "SCENE/tilemap_v1", true));
        ObjectNode request =
                JSON.createObjectNode()
                        .put("schema_version", 1)
                        .put("format", "SCENE/tilemap_v1")
                        .put("version", 1);
        ArrayNode layers = request.putArray("layers");
        for (int i = 0; i < 4; i++) {
            ObjectNode layer =
                    layers.addObject()
                            .put("active", true)
                            .put("glyph_asset_id", 16909060)
                            .put("tile_size", 8)
                            .put("parallax_factor_x", 1.0)
                            .put("parallax_factor_y", 0.5)
                            .put("width", 1)
                            .put("height", 1);
            layer.putArray("tiles")
                    .addObject()
                    .put("active", true)
                    .put("glyph_id", i)
                    .put("palette_id", 0)
                    .put("flip_x", (i & 1) != 0)
                    .put("flip_y", (i & 2) != 0);
        }
        JSON.writeValue(asset(id).resolve("scene-bank.pack-request.json").toFile(), request);
    }

    private ObjectNode manifest(int id, String type, String format, boolean preload)
            throws Exception {
        Files.createDirectories(asset(id));
        ObjectNode manifest =
                JSON.createObjectNode()
                        .put("schema_version", 1)
                        .put("asset_uuid", "contract-" + id)
                        .put("name", "asset_" + id)
                        .put("type", type);
        manifest.putObject("output").put("format", format).put("codec", "NONE");
        manifest.putObject("preload").put("enabled", preload);
        return manifest;
    }

    private void registry(int... ids) throws Exception {
        Path path = projectRoot.resolve("assets/.prometeu/index.json");
        Files.createDirectories(path.getParent());
        ObjectNode registry =
                JSON.createObjectNode().put("schema_version", 1).put("next_asset_id", 16909061);
        ArrayNode assets = registry.putArray("assets");
        for (int id : ids)
            assets.addObject()
                    .put("asset_id", id)
                    .put("asset_uuid", "contract-" + id)
                    .put("root", "asset-" + id)
                    .put("included_in_build", true);
        JSON.writeValue(path.toFile(), registry);
    }

    private Path asset(int id) {
        return projectRoot.resolve("assets/asset-" + id);
    }

    private PackerProjectContext project() {
        return new PackerProjectContext("contract", projectRoot);
    }

    private FileSystemPackerWorkspaceService service() {
        var foundation = new PackerWorkspaceFoundation(JSON);
        var parser = new PackerAssetDeclarationParser(JSON);
        var cache = new FileSystemPackerCacheRepository(JSON);
        var materializer = new PackerRuntimeAssetMaterializer(new PackerAssetWalker(JSON));
        var registry =
                new PackerRuntimeRegistry(
                        new PackerRuntimeLoader(foundation, parser, cache, materializer));
        var resolver = new PackerAssetReferenceResolver(foundation.lookup());
        return new FileSystemPackerWorkspaceService(
                JSON,
                foundation,
                new PackerAssetDetailsService(registry, resolver),
                new PackerAssetActionReadService(registry, resolver, foundation.lookup()),
                new PackerRuntimePatchService(parser, materializer),
                registry,
                cache,
                new PackerProjectWriteCoordinator(),
                event -> {});
    }
}
