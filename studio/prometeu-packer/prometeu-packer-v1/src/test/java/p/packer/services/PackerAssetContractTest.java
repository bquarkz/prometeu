package p.packer.services;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import p.packer.messages.*;
import p.packer.repositories.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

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
        ((ObjectNode) manifest.path("output").path("pipeline").path("palettes").get(0)).put("index", -1);
        JSON.writeValue(manifestPath.toFile(), manifest);
        final var result = p.packer.testing.PackerPreflightTestSupport.pack(service(), new PackWorkspaceRequest(project()));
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
        var result = p.packer.testing.PackerPreflightTestSupport.pack(service(), new PackWorkspaceRequest(project()));
        assertEquals(PackerOperationStatus.PARTIAL, result.status());
        assertTrue(result.result().emittedArtifacts().isEmpty());
    }

    private Envelope pack() throws Exception {
        final var result = p.packer.testing.PackerPreflightTestSupport.pack(service(), new PackWorkspaceRequest(project()));
        assertEquals(PackerOperationStatus.SUCCESS, result.status(), result.toString());
        final byte[] bytes = Files.readAllBytes(projectRoot.resolve("build/assets.pa"));
        final ByteBuffer prelude = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        assertArrayEquals(new byte[]{'A', 'S', 'P', 'A'}, Arrays.copyOf(bytes, 4));
        assertEquals(1, prelude.getInt(4));
        int headerLength = prelude.getInt(8);
        assertTrue(headerLength > 0);
        assertEquals(32L + headerLength, prelude.getLong(12));
        assertArrayEquals(new byte[12], Arrays.copyOfRange(bytes, 20, 32));
        int payloadOffset = Math.toIntExact(prelude.getLong(12));
        JsonNode header = JSON.readTree(Arrays.copyOfRange(bytes, 32, payloadOffset));
        assertEquals(JSON.readTree(projectRoot.resolve("build/asset_table.json").toFile()), header.path("asset_table"));
        assertEquals(JSON.readTree(projectRoot.resolve("build/preload.json").toFile()), header.path("preload"));
        return new Envelope(bytes, header, payloadOffset);
    }

    private record Envelope(byte[] bytes, JsonNode header, int payloadOffset) {
        byte[] slice(JsonNode entry) {
            int start = payloadOffset + entry.path("offset").asInt();
            int end = start + entry.path("size").asInt();
            assertTrue(start >= payloadOffset && end <= bytes.length);
            return Arrays.copyOfRange(bytes, start, end);
        }
    }

    private byte[] expectedGlyph(int tileSize, int palettes) throws Exception {
        byte[] expected = new byte[12 + tileSize * tileSize + palettes * 96];
        expected[2] = (byte) tileSize;
        expected[4] = (byte) tileSize;
        for (int y = 0; y < tileSize; y++) {
            for (int x = 0; x < tileSize; x++) expected[12 + y * tileSize + x] = (byte) (x % 4);
        }
        byte[] colors = hex("glyph-colors.hex");
        for (int palette = 0; palette < palettes; palette++) {
            System.arraycopy(colors, 0, expected, 12 + tileSize * tileSize + palette * 96, colors.length);
        }
        return expected;
    }

    private void glyph(int id, int tileSize, int palettes, boolean preload) throws Exception {
        ObjectNode manifest = manifest(id, "glyph_bank", "GLYPH/indexed_v1", preload);
        ObjectNode output = (ObjectNode) manifest.path("output");
        output.putObject("metadata").put("tile_size", tileSize + "x" + tileSize).put("specialization", "tilemap");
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
        JSON.writeValue(asset(id).resolve("asset.json").toFile(), manifest(id, "scene_bank", "SCENE/tilemap_v1", true));
        ObjectNode request = JSON.createObjectNode().put("schema_version", 1).put("format", "SCENE/tilemap_v1").put("version", 1);
        ArrayNode layers = request.putArray("layers");
        for (int i = 0; i < 4; i++) {
            ObjectNode layer = layers.addObject().put("active", true).put("glyph_asset_id", 16909060)
                    .put("tile_size", 8).put("parallax_factor_x", 1.0).put("parallax_factor_y", 0.5)
                    .put("width", 1).put("height", 1);
            layer.putArray("tiles").addObject().put("active", true).put("glyph_id", i)
                    .put("palette_id", 0).put("flip_x", (i & 1) != 0).put("flip_y", (i & 2) != 0);
        }
        JSON.writeValue(asset(id).resolve("scene-bank.pack-request.json").toFile(), request);
    }

    private ObjectNode manifest(int id, String type, String format, boolean preload) throws Exception {
        Files.createDirectories(asset(id));
        ObjectNode manifest = JSON.createObjectNode().put("schema_version", 1).put("asset_uuid", "contract-" + id)
                .put("name", "asset_" + id).put("type", type);
        manifest.putObject("output").put("format", format).put("codec", "NONE");
        manifest.putObject("preload").put("enabled", preload);
        return manifest;
    }

    private void registry(int... ids) throws Exception {
        Path path = projectRoot.resolve("assets/.prometeu/index.json");
        Files.createDirectories(path.getParent());
        ObjectNode registry = JSON.createObjectNode().put("schema_version", 1).put("next_asset_id", 16909061);
        ArrayNode assets = registry.putArray("assets");
        for (int id : ids) assets.addObject().put("asset_id", id).put("asset_uuid", "contract-" + id)
                .put("root", "asset-" + id).put("included_in_build", true);
        JSON.writeValue(path.toFile(), registry);
    }

    private Path asset(int id) { return projectRoot.resolve("assets/asset-" + id); }
    private PackerProjectContext project() { return new PackerProjectContext("contract", projectRoot); }
    private byte[] hex(String name) throws Exception {
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/fixtures/contracts/" + name))) {
            return HexFormat.of().parseHex(new String(input.readAllBytes(), StandardCharsets.UTF_8).replaceAll("\\s", ""));
        }
    }

    private FileSystemPackerWorkspaceService service() {
        var foundation = new PackerWorkspaceFoundation(JSON);
        var parser = new PackerAssetDeclarationParser(JSON);
        var cache = new FileSystemPackerCacheRepository(JSON);
        var materializer = new PackerRuntimeAssetMaterializer(new PackerAssetWalker(JSON));
        var registry = new PackerRuntimeRegistry(new PackerRuntimeLoader(foundation, parser, cache, materializer));
        var resolver = new PackerAssetReferenceResolver(foundation.lookup());
        return new FileSystemPackerWorkspaceService(JSON, foundation,
                new PackerAssetDetailsService(registry, resolver),
                new PackerAssetActionReadService(registry, resolver, foundation.lookup()),
                new PackerRuntimePatchService(parser, materializer), registry, cache,
                new PackerProjectWriteCoordinator(), event -> {});
    }
}
