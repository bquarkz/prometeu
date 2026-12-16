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

    @ParameterizedTest
    @CsvSource({"8,1", "16,3", "32,64"})
    void glyphPayloadMatchesDirectoryPixelsAndRgba(int tileSize, int paletteCount) throws Exception {
        glyph(7, tileSize, paletteCount, true);
        registry(7);
        final Envelope packed = pack();
        final JsonNode entry = packed.header().path("asset_table").get(0);
        assertEquals("GLYPH", entry.path("bank_type").asText());
        assertEquals("NONE", entry.path("codec").asText());
        assertEquals(tileSize, entry.path("metadata").path("tile_size").asInt());
        assertEquals(1, entry.path("metadata").path("version").asInt());
        assertEquals("tilemap", entry.path("metadata").path("specialization").asText());
        assertEquals(1, entry.path("metadata").path("glyph_count").asInt());
        assertEquals(tileSize * tileSize, entry.path("metadata").path("pixel_count").asInt());
        assertEquals(paletteCount, entry.path("metadata").path("palette_count").asInt());
        assertEquals(12 + tileSize * tileSize + paletteCount * 96, entry.path("size").asInt());
        assertEquals(12 + tileSize * tileSize + paletteCount * 96, entry.path("decoded_size").asInt());
        assertArrayEquals(expectedGlyph(tileSize, paletteCount), packed.slice(entry));
    }

    @Test
    void embeddedHeaderAddressesMultipleAssetsAndPreloadsByBankIdentity() throws Exception {
        glyph(7, 8, 1, true);
        glyph(33, 8, 1, false);
        glyph(16909060, 8, 1, true);
        // The four active map cells refer to four live glyphs; the last three use color index zero.
        var bank = asset(16909060);
        var manifest = (ObjectNode) JSON.readTree(bank.resolve("asset.json").toFile());
        var blank = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) blank.setRGB(x, y, 0xff123456);
        for (int i = 1; i < 4; i++) {
            String name = "blank-" + i + ".png";
            ImageIO.write(blank, "png", bank.resolve(name).toFile());
            manifest.withArray("artifacts").addObject().put("file", name).put("index", i);
        }
        JSON.writeValue(bank.resolve("asset.json").toFile(), manifest);
        GlyphGroupFixture.attach(JSON, bank, COLORS);
        scene(99);
        // Deliberately unsorted registry; asset identity must not become list index or slot.
        registry(16909060, 99, 33, 7);
        final Envelope packed = pack();
        final JsonNode entries = packed.header().path("asset_table");
        assertEquals(List.of(7, 33, 99, 16909060),
                java.util.stream.StreamSupport.stream(entries.spliterator(), false)
                        .map(e -> e.path("asset_id").asInt()).toList());
        assertEquals(JSON.readTree("""
                [{"asset_id":7,"slot":0},{"asset_id":99,"slot":0},{"asset_id":16909060,"slot":1}]
                """), packed.header().path("preload"));
        int end = 0;
        for (JsonNode entry : entries) {
            assertEquals(end, entry.path("offset").asInt(), "offset is payload-relative and contiguous");
            assertEquals("NONE", entry.path("codec").asText());
            if (entry.path("asset_id").asInt() == 99) {
                assertEquals("TILEMAP", entry.path("bank_type").asText());
                assertEquals(1, entry.path("metadata").path("version").asInt());
                assertEquals(4, entry.path("metadata").path("layer_count").asInt());
                assertEquals(96, entry.path("decoded_size").asInt()); // 4 * (16 overhead + 8 tile)
                assertArrayEquals(hex("tilemap-v1.hex"), packed.slice(entry));
            } else if (entry.path("asset_id").asInt() == 16909060) {
                var payload = packed.slice(entry);
                assertEquals(4, entry.path("metadata").path("glyph_count").asInt());
                assertEquals(4 * 12 + 4 * 64 + 96, payload.length);
                for (int i = 0; i < 4; i++) {
                    assertEquals(i, Byte.toUnsignedInt(payload[i * 12]));
                    assertEquals(i * 64, Byte.toUnsignedInt(payload[i * 12 + 8]));
                }
            } else {
                assertArrayEquals(expectedGlyph(8, 1), packed.slice(entry));
            }
            end += entry.path("size").asInt();
        }
        assertEquals(packed.bytes().length, packed.payloadOffset() + end, "no unaddressed/trailing payload");
    }

    @Test
    void invalidPaletteCannotPublishAnAssetArtifact() throws Exception {
        glyph(7, 8, 1, true);
        registry(7);
        Path manifestPath = asset(7).resolve("asset.json");
        ObjectNode manifest = (ObjectNode) JSON.readTree(manifestPath.toFile());
        ((ObjectNode) manifest.path("output").path("pipeline").path("palettes").get(0)).put("index", -1);
        JSON.writeValue(manifestPath.toFile(), manifest);
        final var result = p.packer.testing.NativePackerTestSupport.pack(service(), new PackWorkspaceRequest(project()));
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
        var result = p.packer.testing.NativePackerTestSupport.pack(service(), new PackWorkspaceRequest(project()));
        assertEquals(PackerOperationStatus.PARTIAL, result.status());
        assertTrue(result.result().emittedArtifacts().isEmpty());
    }

    @Test
    void spriteCarriesRectangularDimensionsAndDensePublishedId() throws Exception {
        glyph(7, 8, 1, true);
        var bank = asset(7);
        var path = bank.resolve("asset.json");
        var manifest = (ObjectNode) JSON.readTree(path.toFile());
        manifest.put("schema_version", 2);
        manifest.putArray("palette_slots").add("palette-0");
        ((ObjectNode) manifest.path("output").path("pipeline").path("palettes").get(0)).put("palette_id", "palette-0");
        var slots = manifest.putArray("glyph_slots");
        for (int i = 0; i < 65536; i++) slots.add("retired-" + i);
        slots.add(manifest.path("artifacts").get(0).path("artifact_id").asText());
        ((ObjectNode) manifest.path("artifacts").get(0)).put("index", 65536);
        ((ObjectNode) manifest.path("output").path("metadata")).put("specialization", "sprite");
        var image = new BufferedImage(32, 48, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 48; y++) for (int x = 0; x < 32; x++) image.setRGB(x, y, 0xff123456);
        ImageIO.write(image, "png", bank.resolve("tile.png").toFile());
        JSON.writeValue(path.toFile(), manifest);
        GlyphGroupFixture.attach(JSON, bank, COLORS);
        registry(7);
        var packed = pack();
        var entry = packed.header().path("asset_table").get(0);
        var bytes = packed.slice(entry);
        assertEquals("sprite", entry.path("metadata").path("specialization").asText());
        assertEquals(0, entry.path("metadata").path("tile_size").asInt());
        assertEquals(1536, entry.path("metadata").path("pixel_count").asInt());
        assertEquals(0, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(0) & 0xffff);
        assertEquals(32, bytes[2]);
        assertEquals(48, bytes[4]);
    }

    @Test
    void pixelBudgetAcceptsExactLimitAndRejectsOneMoreGlyph() throws Exception {
        glyph(7, 8, 1, true);
        var bank = asset(7);
        var path = bank.resolve("asset.json");
        var manifest = (ObjectNode) JSON.readTree(path.toFile());
        ((ObjectNode) manifest.path("output").path("metadata")).put("specialization", "sprite");
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 512; y++) for (int x = 0; x < 512; x++) image.setRGB(x, y, 0xff123456);
        var artifacts = manifest.putArray("artifacts");
        ImageIO.write(image, "png", bank.resolve("frame.png").toFile());
        artifacts.addObject().put("file", "frame.png").put("index", 0);
        JSON.writeValue(path.toFile(), manifest);
        GlyphGroupFixture.attach(JSON, bank, COLORS);
        registry(7);
        var packed = pack();
        var entry = packed.header().path("asset_table").get(0);
        assertEquals(262144, entry.path("metadata").path("pixel_count").asInt());
        var directory = ByteBuffer.wrap(packed.slice(entry)).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(512, Short.toUnsignedInt(directory.getShort(2)));
        assertEquals(512, Short.toUnsignedInt(directory.getShort(4)));
        manifest = (ObjectNode) JSON.readTree(path.toFile());
        var tiny = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) tiny.setRGB(x, y, 0xff123456);
        ImageIO.write(tiny, "png", bank.resolve("extra.png").toFile());
        manifest.withArray("artifacts").addObject().put("file", "extra.png").put("index", 1);
        JSON.writeValue(path.toFile(), manifest);
        GlyphGroupFixture.attach(JSON, bank, COLORS);
        var result = p.packer.testing.NativePackerTestSupport.pack(service(), new PackWorkspaceRequest(project()));
        assertEquals(PackerOperationStatus.PARTIAL, result.status());
        assertTrue(result.result().emittedArtifacts().isEmpty());
    }

    private Envelope pack() throws Exception {
        final var result = p.packer.testing.NativePackerTestSupport.pack(service(), new PackWorkspaceRequest(project()));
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
