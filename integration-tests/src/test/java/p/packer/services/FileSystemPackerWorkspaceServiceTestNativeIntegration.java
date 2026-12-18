package p.packer.services;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.dtos.PackerPackPlanDTO.Preload;
import p.packer.messages.*;
import p.packer.messages.assets.*;
import p.packer.repositories.FileSystemPackerCacheRepository;
import p.packer.repositories.PackerAssetWalker;
import p.packer.repositories.PackerRuntimeAssetMaterializer;
import p.packer.repositories.PackerRuntimeLoader;
import p.packer.repositories.PackerRuntimeRegistry;
import p.packer.testing.NativePackerTestSupport;
import p.packer.testing.PackerFixtureLocator;

final class FileSystemPackerWorkspaceServiceTestNativeIntegration {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir Path tempDir;

    @Test
    void packWorkspaceEmitsGlyphBankArtifactsFromFrozenSnapshot() throws Exception {
        final Path projectRoot =
                copyFixture("workspaces/managed-basic", tempDir.resolve("pack-workspace-success"));
        final Path assetRoot = projectRoot.resolve("assets/ui/atlas");
        final Path manifestPath = assetRoot.resolve("asset.json");
        writeTilePng(assetRoot.resolve("confirm.png"), 16);

        final ObjectNode manifest = (ObjectNode) MAPPER.readTree(manifestPath.toFile());
        final ObjectNode output = (ObjectNode) manifest.path("output");
        output.putObject("metadata").put("tile_size", "16x16").put("specialization", "tilemap");
        final ObjectNode pipeline = output.putObject("pipeline");
        final var palettes = pipeline.putArray("palettes");
        final ObjectNode palette = palettes.addObject();
        palette.put("index", 0);
        palette.putObject("palette").putArray("rgba8888").add(0xFF0000FF);
        final var artifacts = manifest.putArray("artifacts");
        artifacts.addObject().put("file", "confirm.png").put("index", 0);
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);

        GlyphGroupFixture.attach(MAPPER, assetRoot, 0xFF0000FF);
        final FileSystemPackerWorkspaceService service = service();
        final var result =
                NativePackerTestSupport.pack(
                        service, new PackWorkspaceRequest(project(projectRoot)));

        assertEquals(PackerOperationStatus.SUCCESS, result.status());
        assertEquals("assets.pa", result.result().canonicalArtifactName());
        assertEquals(1, result.result().packedAssetCount());
        assertEquals(4, result.result().emittedArtifacts().size());
        assertTrue(Files.isRegularFile(projectRoot.resolve("build/assets.pa")));
        assertTrue(Files.isRegularFile(projectRoot.resolve("build/asset_table.json")));
        assertTrue(Files.isRegularFile(projectRoot.resolve("build/preload.json")));
        assertTrue(Files.isRegularFile(projectRoot.resolve("build/asset_table_metadata.json")));

        final byte[] assetsPa = Files.readAllBytes(projectRoot.resolve("build/assets.pa"));
        assertTrue(assetsPa.length > 32);
        assertEquals('A', assetsPa[0]);
        assertEquals('S', assetsPa[1]);
        assertEquals('P', assetsPa[2]);
        assertEquals('A', assetsPa[3]);
        assertEquals(1, readLeInt(assetsPa, 4));
        assertEquals(32 + readLeInt(assetsPa, 8), readLeLong(assetsPa, 12));

        final var assetTable =
                MAPPER.readTree(projectRoot.resolve("build/asset_table.json").toFile());
        assertEquals(1, assetTable.size());
        final int payloadOffset = (int) readLeLong(assetsPa, 12);
        final int assetOffset = assetTable.get(0).path("offset").asInt();
        final int packedPixelBytes =
                12 * assetTable.get(0).path("metadata").path("glyph_count").asInt()
                        + assetTable.get(0).path("metadata").path("pixel_count").asInt();
        final int paletteStart = payloadOffset + assetOffset + packedPixelBytes;
        assertEquals(0xFF, assetsPa[paletteStart] & 0xFF);
        assertEquals(0x00, assetsPa[paletteStart + 1] & 0xFF);
        assertEquals(0x00, assetsPa[paletteStart + 2] & 0xFF);
        assertEquals(0xFF, assetsPa[paletteStart + 3] & 0xFF);
        assertEquals(1, assetTable.get(0).path("asset_id").asInt());
        assertEquals("GLYPH", assetTable.get(0).path("bank_type").asText());
        assertEquals("NONE", assetTable.get(0).path("codec").asText());
        assertEquals(1, assetTable.get(0).path("metadata").path("version").asInt());
        assertEquals(16, assetTable.get(0).path("metadata").path("tile_size").asInt());
        assertEquals(1, assetTable.get(0).path("metadata").path("glyph_count").asInt());
        assertEquals(256, assetTable.get(0).path("metadata").path("pixel_count").asInt());
        assertEquals(1, assetTable.get(0).path("metadata").path("palette_count").asInt());
        assertEquals(1, assetTable.get(0).path("metadata").path("palette_authored").asInt());
        assertEquals(12 + 256 + 96, assetTable.get(0).path("size").asInt());
        assertEquals(12 + 256 + 96, assetTable.get(0).path("decoded_size").asInt());
        assertTrue(assetTable.get(0).path("metadata").path("pipeline").isMissingNode());

        final var preload = MAPPER.readTree(projectRoot.resolve("build/preload.json").toFile());
        assertEquals(1, preload.size());
        assertEquals(1, preload.get(0).path("asset_id").asInt());
        assertEquals(0, preload.get(0).path("slot").asInt());

        final var assetTableMetadata =
                MAPPER.readTree(projectRoot.resolve("build/asset_table_metadata.json").toFile());
        assertEquals(1, assetTableMetadata.size());
        assertEquals(
                1, assetTableMetadata.get(0).path("metadata").path("palette_authored").asInt());
        assertEquals(
                1,
                assetTableMetadata
                        .get(0)
                        .path("metadata")
                        .path("pipeline")
                        .path("palettes")
                        .size());
        assertEquals(
                0,
                assetTableMetadata
                        .get(0)
                        .path("metadata")
                        .path("pipeline")
                        .path("palettes")
                        .get(0)
                        .path("index")
                        .asInt());
    }

    @Test
    void packWorkspaceCompactsSparsePaletteAndPublishesItsDenseIndex() throws Exception {
        final Path projectRoot =
                copyFixture(
                        "workspaces/managed-basic",
                        tempDir.resolve("pack-workspace-palette-count-7"));
        final Path assetRoot = projectRoot.resolve("assets/ui/atlas");
        final Path manifestPath = assetRoot.resolve("asset.json");
        writeTilePng(assetRoot.resolve("confirm.png"), 16);

        final ObjectNode manifest = (ObjectNode) MAPPER.readTree(manifestPath.toFile());
        final ObjectNode output = (ObjectNode) manifest.path("output");
        output.putObject("metadata").put("tile_size", "16x16").put("specialization", "tilemap");
        final ObjectNode pipeline = output.putObject("pipeline");
        final var palettes = pipeline.putArray("palettes");
        final ObjectNode palette = palettes.addObject();
        palette.put("index", 6);
        palette.putObject("palette").putArray("rgba8888").add(0xFF0000FF);
        final var artifacts = manifest.putArray("artifacts");
        artifacts.addObject().put("file", "confirm.png").put("index", 0);
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);

        GlyphGroupFixture.attach(MAPPER, assetRoot, 0xFF0000FF);
        final FileSystemPackerWorkspaceService service = service();
        final var result =
                NativePackerTestSupport.pack(
                        service, new PackWorkspaceRequest(project(projectRoot)));

        assertEquals(PackerOperationStatus.SUCCESS, result.status());
        final byte[] assetsPa = Files.readAllBytes(projectRoot.resolve("build/assets.pa"));
        final var assetTable =
                MAPPER.readTree(projectRoot.resolve("build/asset_table.json").toFile());
        assertEquals(1, assetTable.get(0).path("metadata").path("palette_count").asInt());
        assertEquals(1, assetTable.get(0).path("metadata").path("palette_authored").asInt());
        assertEquals(12 + 256 + 96, assetTable.get(0).path("size").asInt());
        assertEquals(12 + 256 + 96, assetTable.get(0).path("decoded_size").asInt());

        final int payloadOffset = (int) readLeLong(assetsPa, 12);
        final int assetOffset = assetTable.get(0).path("offset").asInt();
        final int packedPixelBytes =
                12 * assetTable.get(0).path("metadata").path("glyph_count").asInt()
                        + assetTable.get(0).path("metadata").path("pixel_count").asInt();
        final int paletteStart = payloadOffset + assetOffset + packedPixelBytes;
        var metadata =
                MAPPER.readTree(projectRoot.resolve("build/asset_table_metadata.json").toFile());
        assertEquals(0, metadata.at("/0/metadata/pipeline/palettes/0/index").intValue());
        assertEquals(0xFF, assetsPa[paletteStart] & 0xFF);
        assertEquals(0x00, assetsPa[paletteStart + 1] & 0xFF);
        assertEquals(0x00, assetsPa[paletteStart + 2] & 0xFF);
        assertEquals(0xFF, assetsPa[paletteStart + 3] & 0xFF);
    }

    @Test
    void packWorkspaceRemapsGlyphTileIndicesUsingGlyphMaterialSchema() throws Exception {
        final Path projectRoot =
                copyFixture(
                        "workspaces/managed-basic",
                        tempDir.resolve("pack-workspace-remap-material"));
        final Path assetRoot = projectRoot.resolve("assets/ui/atlas");
        final Path manifestPath = assetRoot.resolve("asset.json");
        writeTwoColorTilePng(assetRoot.resolve("confirm.png"), 16);

        final ObjectNode manifest = (ObjectNode) MAPPER.readTree(manifestPath.toFile());
        final ObjectNode output = (ObjectNode) manifest.path("output");
        output.putObject("metadata").put("tile_size", "16x16").put("specialization", "tilemap");
        final ObjectNode pipeline = output.putObject("pipeline");
        final var palettes = pipeline.putArray("palettes");
        final ObjectNode palette = palettes.addObject();
        palette.put("index", 0);
        palette.putObject("palette").putArray("rgba8888").add(0x00FF00FF).add(0xFF0000FF);
        final var artifacts = manifest.putArray("artifacts");
        artifacts
                .addObject()
                .put("artifact_id", "art-confirm")
                .put("file", "confirm.png")
                .put("index", 0);
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);
        writeGlyphMaterialJson(
                assetRoot,
                """
                {
                  "schema_version": 1,
                  "schemas": [
                    {
                      "schema_id": "schema-1",
                      "status": "ok",
                      "version": 1,
                      "material_indices": {
                        "0": "#00FF00",
                        "1": "#FF0000"
                      },
                      "artifact_bindings": [
                        {
                          "artifact_id": "art-confirm",
                          "fingerprint": "%s"
                        }
                      ]
                    }
                  ],
                  "palettes": [
                    {
                      "palette_id": "palette-1",
                      "schema_id": "schema-1",
                      "version": 1,
                      "colors": [ "#00FF00", "#FF0000" ]
                    }
                  ]
                }
                """
                        .formatted(fingerprint(assetRoot.resolve("confirm.png"))));

        final FileSystemPackerWorkspaceService service = service();
        final var result =
                NativePackerTestSupport.pack(
                        service, new PackWorkspaceRequest(project(projectRoot)));

        assertEquals(PackerOperationStatus.SUCCESS, result.status());
        final byte[] assetsPa = Files.readAllBytes(projectRoot.resolve("build/assets.pa"));
        final int payloadOffset = (int) readLeLong(assetsPa, 12);
        final var assetTable =
                MAPPER.readTree(projectRoot.resolve("build/asset_table.json").toFile());
        final int assetOffset = assetTable.get(0).path("offset").asInt();
        assertEquals(1, assetsPa[payloadOffset + assetOffset + 12] & 0xFF);
    }

    @Test
    void validateAndPackIgnoreBlockingDiagnosticsFromUnselectedTileFiles() throws Exception {
        final Path projectRoot =
                copyFixture("workspaces/managed-basic", tempDir.resolve("pack-ignore-unselected"));
        final Path assetRoot = projectRoot.resolve("assets/ui/atlas");
        final Path manifestPath = assetRoot.resolve("asset.json");
        writeTilePng(assetRoot.resolve("selected.png"), 16);
        writeTilePng(assetRoot.resolve("unused-bad.png"), 32);

        final ObjectNode manifest = (ObjectNode) MAPPER.readTree(manifestPath.toFile());
        final ObjectNode output = (ObjectNode) manifest.path("output");
        output.putObject("metadata").put("tile_size", "16x16").put("specialization", "tilemap");
        final ObjectNode pipeline = output.putObject("pipeline");
        final var palettes = pipeline.putArray("palettes");
        final ObjectNode palette = palettes.addObject();
        palette.put("index", 0);
        palette.putObject("palette").putArray("rgba8888").add(0xFF0000FF);
        final var artifacts = manifest.putArray("artifacts");
        artifacts.addObject().put("file", "selected.png").put("index", 0);
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(manifestPath.toFile(), manifest);

        GlyphGroupFixture.attach(MAPPER, assetRoot, 0xFF0000FF);
        final FileSystemPackerWorkspaceService service = service();
        final var validation =
                service.validatePackWorkspace(
                        new ValidatePackWorkspaceRequest(project(projectRoot)));
        final var pack =
                NativePackerTestSupport.pack(
                        service, new PackWorkspaceRequest(project(projectRoot)));

        assertEquals(PackerOperationStatus.SUCCESS, validation.status());
        assertTrue(validation.canPack());
        assertEquals(PackerOperationStatus.SUCCESS, pack.status());
        assertTrue(Files.isRegularFile(projectRoot.resolve("build/assets.pa")));
    }

    private PackerProjectContext project(Path root) {
        return new PackerProjectContext("main", root);
    }

    @Test
    void planProjectsPreloadSlotsByRuntimeTypeWithoutPublishingArtifacts() throws Exception {
        final Path root = tempDir.resolve("plan-audio");
        final Path assets = Files.createDirectories(root.resolve("assets"));
        final Path registryDirectory = Files.createDirectories(assets.resolve(".prometeu"));
        final var registry =
                MAPPER.createObjectNode().put("schema_version", 1).put("next_asset_id", 10);
        final var entries = registry.putArray("assets");
        final Path fixture = PackerFixtureLocator.fixtureRoot("audio");
        // Deliberately enter IDs out of order; SOUND and MUSIC have distinct slot sequences.
        for (int id : List.of(7, 2, 9, 5)) {
            boolean music = id == 2;
            Path bank = Files.createDirectories(assets.resolve("bank" + id));
            String composition = music ? "mixed-music.json" : "pcm-only.json";
            for (String file :
                    music
                            ? List.of(composition, "mono.wav", "stereo.wav")
                            : List.of(composition, "mono.wav"))
                Files.copy(fixture.resolve(file), bank.resolve(file));
            var manifest =
                    MAPPER.createObjectNode()
                            .put("schema_version", 1)
                            .put("asset_uuid", "bank-" + id)
                            .put("name", "bank" + id)
                            .put("type", music ? "music_bank" : "sound_bank");
            manifest.putObject("output")
                    .put("format", music ? "MUSIC/bank_v1" : "SOUND/bank_v1")
                    .put("codec", "NONE");
            manifest.putObject("preload").put("enabled", id != 9);
            manifest.putArray("artifacts").addObject().put("file", composition).put("index", 0);
            MAPPER.writeValue(bank.resolve("asset.json").toFile(), manifest);
            entries.addObject()
                    .put("asset_id", id)
                    .put("asset_uuid", "bank-" + id)
                    .put("root", "bank" + id)
                    .put("included_in_build", true);
        }
        MAPPER.writeValue(registryDirectory.resolve("index.json").toFile(), registry);
        var service = service();
        var plan = service.planPackWorkspace(project(root));
        assertTrue(
                plan.diagnostics().stream().noneMatch(d -> d.blocking()),
                plan.diagnostics().toString());
        assertEquals(
                List.of(
                        new Preload(2, 0, "MUSIC"),
                        new Preload(5, 0, "SOUNDS"),
                        new Preload(7, 1, "SOUNDS")),
                plan.preload());
        assertFalse(Files.exists(root.resolve("build/assets.pa")));
        assertEquals(
                PackerOperationStatus.SUCCESS,
                NativePackerTestSupport.pack(service, new PackWorkspaceRequest(project(root)))
                        .status());
        var emitted = MAPPER.readTree(root.resolve("build/preload.json").toFile());
        assertEquals(plan.preload().size(), emitted.size());
        for (int index = 0; index < emitted.size(); index++) {
            assertEquals(
                    plan.preload().get(index).assetId(),
                    emitted.get(index).path("asset_id").asInt());
            assertEquals(plan.preload().get(index).slot(), emitted.get(index).path("slot").asInt());
        }
    }

    @Test
    void packsSoundAndSelfContainedMusicThroughExistingWorkspacePipeline() throws Exception {
        Path projectRoot = copyFixture("workspaces/orphan-valid", tempDir.resolve("audio-packing"));
        Path fixture = PackerFixtureLocator.fixtureRoot("audio");
        Path musicRoot = projectRoot.resolve("assets/music");
        Files.createDirectories(musicRoot);
        for (String file : List.of("mixed-music.json", "mono.wav", "stereo.wav"))
            Files.copy(fixture.resolve(file), musicRoot.resolve(file));
        Files.writeString(
                musicRoot.resolve("asset.json"),
                """
                {"schema_version":1,"asset_uuid":"music-uuid","name":"stage","type":"music_bank","output":{"format":"MUSIC/bank_v1","codec":"NONE"},"preload":{"enabled":true},"artifacts":[{"file":"mixed-music.json","index":0}]}
                """);
        var service = service();
        var context = project(projectRoot);
        assertEquals(
                PackerOperationStatus.SUCCESS,
                service.registerAsset(
                                new RegisterAssetRequest(
                                        context,
                                        AssetReference.forRelativeAssetRoot("orphans/ui_sounds")))
                        .status());
        assertEquals(
                PackerOperationStatus.SUCCESS,
                service.registerAsset(
                                new RegisterAssetRequest(
                                        context, AssetReference.forRelativeAssetRoot("music")))
                        .status());
        var result = NativePackerTestSupport.pack(service, new PackWorkspaceRequest(context));
        assertEquals(PackerOperationStatus.SUCCESS, result.status(), result.summary());
        var table = MAPPER.readTree(projectRoot.resolve("build/asset_table.json").toFile());
        assertEquals(2, table.size());
        byte[] first = Files.readAllBytes(projectRoot.resolve("build/assets.pa"));
        int payload = (int) readLeLong(first, 12);
        boolean found = false;
        for (var asset : table) {
            if (asset.path("bank_type").asText().equals("MUSIC")) {
                found = true;
                int begin = payload + asset.path("offset").asInt();
                int end = begin + asset.path("size").asInt();
                assertArrayEquals(
                        Files.readAllBytes(fixture.resolve("mixed-music.mbnk")),
                        Arrays.copyOfRange(first, begin, end));
                assertEquals(6395, asset.path("decoded_size").asInt());
            }
        }
        assertTrue(found);
        assertEquals(1, MAPPER.readTree(projectRoot.resolve("build/preload.json").toFile()).size());
        assertEquals(
                PackerOperationStatus.SUCCESS,
                NativePackerTestSupport.pack(service, new PackWorkspaceRequest(context)).status());
        assertArrayEquals(first, Files.readAllBytes(projectRoot.resolve("build/assets.pa")));
        byte[] changed = Files.readAllBytes(musicRoot.resolve("mono.wav"));
        changed[44] = 100;
        Files.write(musicRoot.resolve("mono.wav"), changed);
        assertEquals(
                PackerOperationStatus.SUCCESS,
                NativePackerTestSupport.pack(service, new PackWorkspaceRequest(context)).status());
        assertFalse(
                Arrays.equals(first, Files.readAllBytes(projectRoot.resolve("build/assets.pa"))));
    }

    private FileSystemPackerWorkspaceService service() {
        final var mapper = new ObjectMapper();
        final var foundation = new PackerWorkspaceFoundation(mapper);
        final var parser = new PackerAssetDeclarationParser(mapper);
        final var assetWalker = new PackerAssetWalker(mapper);
        final var cacheRepository = new FileSystemPackerCacheRepository(mapper);
        final var assetMaterializer = new PackerRuntimeAssetMaterializer(assetWalker);
        final var runtimeRegistry =
                new PackerRuntimeRegistry(
                        new PackerRuntimeLoader(
                                foundation, parser, cacheRepository, assetMaterializer));
        final var resolver = new PackerAssetReferenceResolver(foundation.lookup());
        final var detailsService = new PackerAssetDetailsService(runtimeRegistry, resolver);
        final var actionReadService =
                new PackerAssetActionReadService(runtimeRegistry, resolver, foundation.lookup());
        final var runtimePatchService = new PackerRuntimePatchService(parser, assetMaterializer);
        final var writeCoordinator = new PackerProjectWriteCoordinator();
        return new FileSystemPackerWorkspaceService(
                new ObjectMapper(),
                foundation,
                detailsService,
                actionReadService,
                runtimePatchService,
                runtimeRegistry,
                cacheRepository,
                writeCoordinator,
                ignored -> {});
    }

    private Path copyFixture(String relativePath, Path targetRoot) throws Exception {
        final Path sourceRoot = PackerFixtureLocator.fixtureRoot(relativePath);
        try (var stream = Files.walk(sourceRoot)) {
            for (Path source : stream.sorted(Comparator.naturalOrder()).toList()) {
                final Path target = targetRoot.resolve(sourceRoot.relativize(source).toString());
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    Files.copy(source, target);
                }
            }
        }
        return targetRoot;
    }

    private void prepareIncludedGlyphBank(Path root) throws Exception {
        var bank = root.resolve("assets/ui/atlas");
        var file = bank.resolve("asset.json");
        var manifest = (ObjectNode) MAPPER.readTree(file.toFile());
        writeTilePng(bank.resolve("base.png"), 16);
        ((ObjectNode) manifest.path("output"))
                .putObject("metadata")
                .put("tile_size", "16x16")
                .put("specialization", "tilemap");
        manifest.putArray("artifacts").addObject().put("file", "base.png").put("index", 0);
        ((ObjectNode) manifest.path("output"))
                .putObject("pipeline")
                .putArray("palettes")
                .addObject()
                .put("index", 0)
                .putObject("palette")
                .putArray("rgba8888")
                .add(0xFF0000FF);
        MAPPER.writeValue(file.toFile(), manifest);
        GlyphGroupFixture.attach(MAPPER, bank, 0xFF0000FF);
    }

    private void writeTilePng(Path path, int tileSize) throws Exception {
        writeSolidTilePng(path, tileSize, 0xFFFF0000);
    }

    private void writeSolidTilePng(Path path, int tileSize, int argb) throws Exception {
        Files.createDirectories(path.getParent());
        final BufferedImage image =
                new BufferedImage(tileSize, tileSize, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < tileSize; y += 1) {
            for (int x = 0; x < tileSize; x += 1) {
                image.setRGB(x, y, argb);
            }
        }
        ImageIO.write(image, "png", path.toFile());
    }

    private void writeTwoColorTilePng(Path path, int tileSize) throws Exception {
        Files.createDirectories(path.getParent());
        final BufferedImage image =
                new BufferedImage(tileSize, tileSize, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < tileSize; y += 1) {
            for (int x = 0; x < tileSize; x += 1) {
                image.setRGB(x, y, (x + y) % 2 == 0 ? 0xFFFF0000 : 0xFF00FF00);
            }
        }
        ImageIO.write(image, "png", path.toFile());
    }

    private void writeGlyphMaterialJson(Path assetRoot, String content) throws Exception {
        Files.writeString(assetRoot.resolve("glyph-material.json"), content);
    }

    private String fingerprint(Path path) throws Exception {
        return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }

    private static int readLeInt(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF)
                | ((bytes[offset + 1] & 0xFF) << 8)
                | ((bytes[offset + 2] & 0xFF) << 16)
                | ((bytes[offset + 3] & 0xFF) << 24);
    }

    private static long readLeLong(byte[] bytes, int offset) {
        return ((long) bytes[offset] & 0xFF)
                | (((long) bytes[offset + 1] & 0xFF) << 8)
                | (((long) bytes[offset + 2] & 0xFF) << 16)
                | (((long) bytes[offset + 3] & 0xFF) << 24)
                | (((long) bytes[offset + 4] & 0xFF) << 32)
                | (((long) bytes[offset + 5] & 0xFF) << 40)
                | (((long) bytes[offset + 6] & 0xFF) << 48)
                | (((long) bytes[offset + 7] & 0xFF) << 56);
    }

    private static int readLeUnsignedShort(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF) | ((bytes[offset + 1] & 0xFF) << 8);
    }
}
