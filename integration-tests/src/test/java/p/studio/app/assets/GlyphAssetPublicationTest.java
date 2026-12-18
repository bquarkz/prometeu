package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.packer.PackerWorkspaceService;
import p.packer.messages.ApplyBankCompositionRequest;
import p.packer.messages.ApplyPaletteOverhaulingRequest;
import p.packer.messages.PackWorkspaceRequest;
import p.packer.messages.PackerOperationStatus;
import p.packer.messages.PackerProjectContext;
import p.packer.messages.ValidatePackWorkspaceRequest;
import p.studio.api.assets.AssetBatches;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.AssetSummary;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.assets.metadata.AssetStudioSceneBankMetadata;
import p.studio.api.assets.metadata.AssetStudioSceneLayerBinding;
import p.studio.api.assets.metadata.AssetStudioSceneTile;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;
import p.studio.app.compiler.InstalledCompilerGateway;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.app.packer.NativePackExecution;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.workspaces.AssetSurfaceContextLoader;
import p.studio.core.assets.FileImageLibrary;
import p.studio.core.assets.PackerAssetCatalog;
import p.studio.core.assets.PackerAssetCommands;
import p.studio.core.assets.metadata.AssetStudioMetadataService;
import p.studio.core.assets.scene.SceneBankWorkflowService;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.shipper.StudioShipperService;

class GlyphAssetPublicationTest {
    @TempDir Path project;
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void copyProject() throws Exception {
        PongAssetFixture.withGlyphs(project, true);
        var path = project.resolve("assets/signals/asset.json");
        var manifest = (ObjectNode) json.readTree(path.toFile());
        ((ObjectNode) manifest.path("output").path("metadata")).put("specialization", "tilemap");
        json.writeValue(path.toFile(), manifest);
    }

    @Test
    void playableBoardResolvesItsTilesAndPreloadDependency() throws Exception {
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var plan = service.planPackWorkspace(new PackerProjectContext(game.name(), project));
            var board =
                    plan.banks().stream()
                            .filter(b -> b.root().equals(project.resolve("assets/board")))
                            .findFirst()
                            .orElseThrow();
            var signals =
                    plan.banks().stream()
                            .filter(b -> b.root().equals(project.resolve("assets/signals")))
                            .findFirst()
                            .orElseThrow();
            assertEquals(List.of(signals.assetId()), board.coldDependencies());
            assertTrue(
                    plan.preload().stream()
                            .anyMatch(b -> b.assetId() == board.assetId() && b.slot() == 0));
            var bytes = buildAssets(game, service);
            var map = json.readTree(project.resolve("build/asset_table.json").toFile());
            var row =
                    StreamSupport.stream(map.spliterator(), false)
                            .filter(b -> "TILEMAP".equals(b.path("bank_type").asText()))
                            .findFirst()
                            .orElseThrow();
            var data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            int header = Math.toIntExact(data.getLong(12)) + row.path("offset").intValue() + 12;
            assertEquals(5, data.getInt(header + 16));
            assertEquals(2, data.getInt(header + 20));
            for (int i = 0; i < 10; i++) {
                int cell = header + 32 + 4 * i;
                assertEquals(i == 6 || i == 8 ? 1 : 0, bytes[cell]);
                if (i == 6 || i == 8)
                    assertEquals(
                            i == 6 ? 0x38caaaff : 0x8de3ffff,
                            colorAtCenter(bytes, data.getShort(cell + 2), bytes[cell + 1]));
            }
        }
    }

    @Test
    void arenaKeepsItsTilemapAfterRenameAndRejectsAnExcludedTarget() throws Exception {
        var catalog =
                new ProjectCatalogService(
                        project.getParent(), json, new ProjectLocalStudioSetupStore(json));
        var game = catalog.openProject(project);
        var arena = project.resolve("scenes/Pong.json");
        var authored = Files.readAllBytes(arena);
        var uuid = UUID.fromString(json.readTree(authored).at("/banks/0/tilemap_uuid").textValue());
        int id = assertArenaTilemap(uuid, "assets.board");
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var commands = new PackerAssetCommands(service);
            var original = board(game, service).reference();
            var moved = commands.move(game, original, "field");
            assertTrue(moved.successful(), moved.summary());
            var replacement =
                    commands.create(
                            game,
                            "board",
                            "Replacement",
                            AssetFamily.SCENE_BANK,
                            "SCENE_TILED_V1",
                            "NONE",
                            false);
            assertTrue(replacement.successful(), replacement.summary());
            assertNotEquals(original, replacement.assetReference());
            writeScene(game, service, replacement.assetRoot(), 0, 0);
            assertTrue(
                    commands.updateBuildParticipation(game, replacement.assetReference(), true)
                            .successful());
        }
        try (var packer = Packer.bootstrap(json, event -> {});
                var workers = Executors.newSingleThreadExecutor()) {
            var reopened = catalog.openProject(project);
            var service = packer.workspaceService();
            var shipper =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(null),
                                    service,
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(InstalledNativePacker.create(service, json))
                            .withManifestExecution(InstalledNativePacker.manifest());
            var setup = ProjectLocalStudioSetup.defaults();
            assertEquals(id, assertArenaTilemap(uuid, "assets.field"));
            assertArrayEquals(authored, Files.readAllBytes(arena));
            var ready =
                    shipper.preparePlay(reopened, setup, event -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(45, TimeUnit.SECONDS);
            assertTrue(ready.success(), ready.diagnostics().toString());
            var build = ready.manifestPath().getParent();
            var files = new LinkedHashMap<Path, byte[]>();
            try (var artifacts = Files.walk(build)) {
                for (var artifact : artifacts.filter(Files::isRegularFile).toList())
                    files.put(artifact, Files.readAllBytes(artifact));
            }
            var commands = new PackerAssetCommands(service);
            assertTrue(
                    commands.updateBuildParticipation(
                                    reopened, AssetReference.forAssetId(id), false)
                            .successful());
            var blocked =
                    shipper.preparePlay(reopened, setup, event -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(45, TimeUnit.SECONDS);
            assertFalse(blocked.success());
            var diagnostics = blocked.diagnostics().toString();
            assertTrue(
                    diagnostics.contains("Arena Pong")
                            && diagnostics.contains("assets.field")
                            && diagnostics.contains("excluded"),
                    diagnostics);
            try (var artifacts = Files.walk(build)) {
                assertEquals(
                        files.keySet(),
                        artifacts.filter(Files::isRegularFile).collect(Collectors.toSet()));
            }
            for (var artifact : files.entrySet())
                assertArrayEquals(artifact.getValue(), Files.readAllBytes(artifact.getKey()));
        }
    }

    private int assertArenaTilemap(UUID uuid, String address) {
        var surface =
                new AssetSurfaceContextLoader()
                        .load(project, FrontendRegistryService.getDefaultProvider());
        var tilemap = surface.resolveTilemap(uuid);
        assertEquals(address, tilemap.address());
        var arena =
                surface.assets().stream()
                        .filter(a -> "assets.data.arenas.lab".equals(a.address()))
                        .findFirst()
                        .orElseThrow();
        var banks = assertInstanceOf(List.class, arena.romValues().get("banks"));
        assertEquals(1, banks.size());
        var ref = assertInstanceOf(FESurfaceContext.AssetTarget.class, banks.getFirst());
        var record =
                surface.assets().stream()
                        .filter(a -> a.assetId() == ref.assetId())
                        .findFirst()
                        .orElseThrow();
        assertEquals("SceneBankDef", record.romModel());
        assertEquals(
                Map.of("family", "scene_bank", "assetId", tilemap.assetId(), "slot", 0),
                record.romValues());
        return tilemap.assetId();
    }

    @Test
    void swapAtlasTilesAndRebuildTheSameCartridge() throws Exception {
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        var library = new FileImageLibrary(project, ignored -> () -> {});
        var source = library.list().getFirst();
        assertEquals(2, source.crops().size());
        assertEquals(source, library.reimport(source.id()));
        var bank = AssetReference.forAssetId(1);
        var bankRoot = project.resolve("assets/signals");
        var palettes = LibraryPaletteEdits.read(json, bankRoot);
        assertEquals(2, palettes.size());
        assertEquals("Moonlight", palettes.getLast().name());
        assertTrue(palettes.getLast().published());

        Map<String, Integer> initial;
        byte[] before;
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            initial = glyphIds(workspace, game, bank);
            assertEquals(2, initial.size());
            before = buildAssets(game, service);

            var entries =
                    workspace.artifacts(game, bank).stream()
                            .map(a ->
                                    new GlyphBanks.Entry(
                                            a.identity().artifactId(),
                                            a.glyphIndex(),
                                            a.sourcePath(),
                                            null,
                                            null,
                                            ""))
                            .toList();
            var positions = StudioGlyphLayout.read(json, bankRoot, entries, 256);
            String first = entries.getFirst().id();
            String second = entries.getLast().id();
            var swapped = Map.of(first, positions.get(second), second, positions.get(first));
            workspace.saveStudioGlyphLayout(game, bank, positions, swapped);
            assertEquals(
                    json.valueToTree(swapped),
                    json.readTree(bankRoot.resolve(StudioGlyphLayout.FILE).toFile()).get("slots"));
        }
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            assertEquals(initial, glyphIds(workspace, game, bank));
            assertArrayEquals(before, buildAssets(game, service));
        }
    }

    @Test
    void deleteAndAppendPreserveTheSurvivingSpriteAfterReopen() throws Exception {
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        var bank = AssetReference.forAssetId(1);
        var bankRoot = project.resolve("assets/signals");
        var manifest = json.readTree(bankRoot.resolve("asset.json").toFile());
        var arrow = manifest.path("artifacts").get(0);
        var diamond = manifest.path("artifacts").get(1);
        var removeArrow =
                new AssetBatches.OrganizeGlyphs(
                        "remove", bank, List.of(diamond.path("file").asText()));
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            writeScene(game, packer.workspaceService(), project.resolve("assets/board"), 1, 0);
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            commit(workspace, game, removeArrow);
            assertEquals(
                    Map.of(diamond.path("artifact_id").asText(), 1),
                    glyphIds(workspace, game, bank));
            byte[] dense = buildAssets(game, service);
            var metadata =
                    json.readTree(project.resolve("build/asset_table_metadata.json").toFile());
            var glyphIndices = metadata.at("/0/metadata/glyph_indices");
            assertEquals(1, glyphIndices.size());
            assertEquals(0, glyphIndices.get(diamond.path("artifact_id").textValue()).intValue());
            assertEquals(0xffad55ff, colorAtCenter(dense, 0, 0));
            assertEquals(0x8de3ffff, colorAtCenter(dense, 0, 1));
            assertEquals(0, colorAtCenter(dense, 1, 0));
        }
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            var source = new FileImageLibrary(project, ignored -> () -> {}).list().getFirst();
            var add =
                    new AssetBatches.LibraryGlyphs(
                            "append", bank, source.id(), List.of(source.crops().getFirst().id()));
            commit(workspace, game, add);
            var ids = glyphIds(workspace, game, bank);
            assertEquals(2, ids.size());
            assertEquals(1, ids.get(diamond.path("artifact_id").asText()));
            assertFalse(ids.containsKey(arrow.path("artifact_id").asText()));
            assertTrue(ids.containsValue(2));
            byte[] withNew = buildAssets(game, service);
            assertEquals(0xffad55ff, colorAtCenter(withNew, 0, 0));
            assertEquals(0x8de3ffff, colorAtCenter(withNew, 0, 1));
            assertEquals(0x38caaaff, colorAtCenter(withNew, 1, 0));

            commit(workspace, game, removeArrow);
            commit(workspace, game, add);
            var addedAgain = glyphIds(workspace, game, bank);
            assertFalse(addedAgain.containsValue(2));
            assertTrue(addedAgain.containsValue(3));
        }
    }

    @Test
    void deletingSuspendedPalettePermanentlyRetiresItsId() throws Exception {
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        var bank = AssetReference.forAssetId(1);
        var root = project.resolve("assets/signals");
        var night = LibraryPaletteEdits.read(json, root).getLast();
        try (var packer = Packer.bootstrap(json, event -> {})) {
            writeScene(game, packer.workspaceService(), project.resolve("assets/board"), 1, 0);
            var workspace =
                    new FileAssetBatchWorkspace(json, packer.workspaceService(), ignored -> null);
            commit(
                    workspace,
                    game,
                    new AssetBatches.EditGlyphPalette(
                            "suspend",
                            bank,
                            night.id(),
                            night.name(),
                            night.colors(),
                            false,
                            night.scheme()));
            commit(
                    workspace,
                    game,
                    new AssetBatches.DeleteGlyphPalette(
                            "delete", bank, night.id(), night.scheme(), night.colors()));
        }
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            String replacement = UUID.randomUUID().toString();
            commit(
                    workspace,
                    game,
                    new AssetBatches.EditGlyphPalette(
                            "replace",
                            bank,
                            replacement,
                            night.name(),
                            night.colors(),
                            true,
                            night.scheme()));
            var slots = json.readTree(root.resolve("asset.json").toFile()).path("palette_slots");
            assertTrue(slots.get(1).isNull());
            assertEquals(replacement, slots.get(2).asText());
            var rebuilt = buildAssets(game, service);
            assertEquals(0x8de3ffff, colorAtCenter(rebuilt, 1, 1));
        }
    }

    @Test
    void fullPaletteTableCanExchangeAnyOneOfIts64Rows() throws Exception {
        var path = project.resolve("assets/signals/asset.json");
        var bank = p.packer.messages.AssetReference.forAssetId(1);
        var context = new PackerProjectContext("pong", project);
        var active = BankPalettePublication.active(json.readTree(path.toFile()));
        var rows = new ArrayList<Map<String, Object>>();
        active.forEach((id, colors) -> rows.add(Map.of("palette_id", id, "rgba8888", colors)));
        while (rows.size() < 64)
            rows.add(
                    Map.of(
                            "palette_id",
                            "variant-" + rows.size(),
                            "rgba8888",
                            rows.getFirst().get("rgba8888")));
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            assertTrue(
                    service.applyPaletteOverhauling(
                                    new ApplyPaletteOverhaulingRequest(context, bank, rows))
                            .success());
            var full = Files.readAllBytes(path);
            rows.add(
                    Map.of(
                            "palette_id",
                            "replacement",
                            "rgba8888",
                            rows.getFirst().get("rgba8888")));
            assertFalse(
                    service.applyPaletteOverhauling(
                                    new ApplyPaletteOverhaulingRequest(context, bank, rows))
                            .success());
            assertArrayEquals(full, Files.readAllBytes(path));
            rows.remove(2);
            assertTrue(
                    service.applyPaletteOverhauling(
                                    new ApplyPaletteOverhaulingRequest(context, bank, rows))
                            .success());
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, new PackWorkspaceRequest(context))
                            .status());
            var ledger = json.readTree(path.toFile()).path("palette_slots");
            assertEquals("replacement", ledger.get(64).asText());
            assertEquals("variant-2", ledger.get(2).asText());
            var packed =
                    json.readTree(project.resolve("build/asset_table_metadata.json").toFile())
                            .at("/0/metadata/pipeline/palettes");
            assertEquals(64, packed.size());
            for (int i = 0; i < packed.size(); i++)
                assertEquals(i, packed.get(i).path("index").asInt());
            assertEquals("replacement", packed.get(63).path("palette_id").asText());
        }
    }

    @Test
    void historicalPaletteSlotsDoNotConsumeRuntimeCapacity() throws Exception {
        var path = project.resolve("assets/signals/asset.json");
        var manifest = (ObjectNode) json.readTree(path.toFile());
        var slots = manifest.withArray("palette_slots");
        while (slots.size() < 64) slots.addNull();
        json.writeValue(path.toFile(), manifest);
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        var id = UUID.randomUUID().toString();
        var bank = AssetReference.forAssetId(1);
        var night = LibraryPaletteEdits.read(json, path.getParent()).getLast();
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            commit(
                    workspace,
                    game,
                    new AssetBatches.EditGlyphPalette(
                            "draft", bank, id, "Dawn", night.colors(), false, night.scheme()));
            commit(
                    workspace,
                    game,
                    new AssetBatches.EditGlyphPalette(
                            "publish", bank, id, "Dawn", night.colors(), true, night.scheme()));
            assertEquals(
                    id, json.readTree(path.toFile()).path("palette_slots").get(64).textValue());
            writeScene(game, service, project.resolve("assets/board"), 1, 64);
            byte[] published = buildAssets(game, service);
            assertPackedDiamond(published, 1, 2);

            slots.set(1, slots.get(2));
            json.writeValue(path.toFile(), manifest);
            var pack =
                    InstalledNativePacker.pack(
                            service,
                            new PackWorkspaceRequest(
                                    new PackerProjectContext(game.name(), project)));
            assertEquals(PackerOperationStatus.PARTIAL, pack.status());
            assertArrayEquals(published, Files.readAllBytes(project.resolve("build/assets.pa")));
        }
    }

    private void commit(
            FileAssetBatchWorkspace workspace,
            ProjectReference game,
            AssetBatches.Mutation mutation) {
        var revision = workspace.revision(game);
        var changes = new AssetBatches.Request(revision, List.of(mutation), List.of(), List.of());
        var preview = workspace.preview(game, null, UUID.randomUUID().toString(), changes);
        assertTrue(preview.canCommit(), preview.diagnostics().toString());
        var result =
                workspace.commit(
                        game, null, UUID.randomUUID().toString(), preview.batchId(), revision);
        assertTrue(result.applied(), result.diagnostics().toString());
    }

    // Decode the V1 directory and its palette block independently of the producer.
    private int colorAtCenter(byte[] cartridge, int glyph, int palette) throws IOException {
        var data = ByteBuffer.wrap(cartridge).order(ByteOrder.LITTLE_ENDIAN);
        int payload = Math.toIntExact(data.getLong(12));
        var table = json.readTree(project.resolve("build/asset_table.json").toFile());
        var bank =
                StreamSupport.stream(table.spliterator(), false)
                        .filter(row -> "GLYPH".equals(row.path("bank_type").asText()))
                        .findFirst()
                        .orElseThrow();
        int base = payload + bank.path("offset").intValue();
        int count = bank.path("metadata").path("glyph_count").intValue();
        int pixelBase = base + count * 12;
        for (int i = 0; i < count; i++) {
            int record = base + i * 12;
            if (Short.toUnsignedInt(data.getShort(record)) != glyph) continue;
            int width = Short.toUnsignedInt(data.getShort(record + 2));
            int height = Short.toUnsignedInt(data.getShort(record + 4));
            int offset = data.getInt(record + 8);
            int index =
                    Byte.toUnsignedInt(
                            cartridge[
                                    pixelBase + offset + (height / 2 - 1) * width + width / 2 - 1]);
            int paletteBase = pixelBase + bank.path("metadata").path("pixel_count").intValue();
            return ByteBuffer.wrap(cartridge).getInt(paletteBase + 4 * (24 * palette + index));
        }
        return 0;
    }

    @Test
    void sceneReferringToRetiredGlyphBlocksPublication() throws Exception {
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        var bank = AssetReference.forAssetId(1);
        var bankRoot = project.resolve("assets/signals");
        var diamond =
                json.readTree(bankRoot.resolve("asset.json").toFile()).path("artifacts").get(1);
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            var scene = board(game, service);
            var scenePath = scene.root().resolve("scene-bank.pack-request.json");
            var remove =
                    new AssetBatches.OrganizeGlyphs(
                            "remove", bank, List.of(diamond.path("file").asText()));
            writeScene(game, service, scene.root(), 0, 0);
            var revision = workspace.revision(game);
            var preview =
                    workspace.preview(
                            game,
                            null,
                            UUID.randomUUID().toString(),
                            new AssetBatches.Request(
                                    revision, List.of(remove), List.of(), List.of()));
            assertFalse(preview.canCommit());
            assertTrue(
                    preview.affectedReferences().stream()
                            .anyMatch(use -> use.location().endsWith("#/layers/0/tiles/0")));
            assertEquals(revision, workspace.revision(game));

            // Keep the accepted request to simulate an external tool publishing stale scene data.
            byte[] staleRequest = Files.readAllBytes(scenePath);
            writeScene(game, service, scene.root(), 1, 0);
            commit(workspace, game, remove);
            byte[] published = buildAssets(game, service);
            Files.write(scenePath, staleRequest);
            var context = new PackerProjectContext(game.name(), project);
            var validation =
                    service.validatePackWorkspace(new ValidatePackWorkspaceRequest(context));
            assertTrue(
                    validation.assets().stream()
                            .flatMap(a -> a.diagnostics().stream())
                            .anyMatch(d ->
                                    "SCENE_GLYPH_UNAVAILABLE".equals(d.code())
                                            && d.message().contains("cell (0,0)")));
            assertEquals(
                    PackerOperationStatus.PARTIAL,
                    InstalledNativePacker.pack(service, new PackWorkspaceRequest(context))
                            .status());
            assertArrayEquals(published, Files.readAllBytes(project.resolve("build/assets.pa")));
            writeScene(game, service, scene.root(), 1, 0);
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, new PackWorkspaceRequest(context))
                            .status());
        }
    }

    private void paintDiamond(
            FileAssetBatchWorkspace workspace,
            ProjectReference game,
            AssetReference bank,
            AssetReference scene,
            AssetBatches.ArtifactInfo diamond,
            String paletteRef) {
        var layers = new ArrayList<AssetBatches.SceneLayer>();
        var cell =
                new AssetBatches.SceneTile(
                        true, diamond.identity(), null, false, false, paletteRef);
        layers.add(new AssetBatches.SceneLayer(true, bank, 16, 1, 1, 1, 1, List.of(cell)));
        for (int i = 1; i < 4; i++)
            layers.add(
                    new AssetBatches.SceneLayer(
                            false,
                            null,
                            0,
                            1,
                            1,
                            1,
                            1,
                            List.of(new AssetBatches.SceneTile(false, null, 0, false, false))));
        commit(workspace, game, new AssetBatches.ComposeTilemap("paint", scene, layers));
    }

    @Test
    void sceneKeepsItsBankWhenTheOldPathIsReused() throws Exception {
        var catalog =
                new ProjectCatalogService(
                        project.getParent(), json, new ProjectLocalStudioSetupStore(json));
        var game = catalog.openProject(project);
        var context = new PackerProjectContext(game.name(), project);
        var pack = new PackWorkspaceRequest(context);
        var bank = AssetReference.forAssetId(1);
        var bankRoot = project.resolve("assets/signals");
        var uuid =
                json.readTree(bankRoot.resolve("asset.json").toFile()).path("asset_uuid").asText();
        var board = project.resolve("assets/board");
        var support = board.resolve("scene-bank.studio.json");
        var request = board.resolve("scene-bank.pack-request.json");
        var packed = project.resolve("build/assets.pa");
        byte[] authored, baseline;
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            var scene = board(game, service);
            var selected = AssetReference.forAssetUuid(uuid);
            var diamond =
                    workspace.artifacts(game, selected).stream()
                            .filter(g -> g.glyphIndex() == 1)
                            .findFirst()
                            .orElseThrow();
            var moon = LibraryPaletteEdits.read(json, bankRoot).getLast();
            paintDiamond(workspace, game, selected, scene.reference(), diamond, moon.id());
            authored = Files.readAllBytes(support);
            var layer = json.readTree(authored).at("/layers/0");
            assertEquals(uuid, layer.path("glyph_bank_uuid").textValue());
            assertFalse(layer.has("tileset_asset_root"));
            assertEquals(
                    uuid,
                    json.readTree(request.toFile()).at("/layers/0/glyph_bank_uuid").textValue());
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, pack).status());
            baseline = Files.readAllBytes(packed);
            assertPackedDiamond(baseline, 1);

            commit(
                    workspace,
                    game,
                    new AssetBatches.MoveGlyphBank(
                            "rename",
                            bank,
                            "markers",
                            List.of(),
                            new GlyphBanks.Details("signals", ""),
                            new GlyphBanks.Details("markers", "")));
            var commands = new PackerAssetCommands(service);
            var other =
                    commands.create(
                            game,
                            "signals",
                            "Signals",
                            AssetFamily.GLYPH_BANK,
                            "GLYPH_INDEXED_V1",
                            "NONE",
                            false);
            assertTrue(other.successful(), other.summary());
            assertTrue(
                    commands.updateBuildParticipation(game, other.assetReference(), false)
                            .successful());
            assertNotEquals(
                    uuid,
                    json.readTree(bankRoot.resolve("asset.json").toFile())
                            .path("asset_uuid")
                            .asText());
        }
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var reopened = catalog.openProject(project);
            var metadata = new AssetStudioMetadataService(json, service);
            var layer =
                    metadata.read(board, AssetFamily.SCENE_BANK)
                            .sceneBankMetadata()
                            .layerBindings()
                            .getFirst();
            assertEquals("markers", layer.tilesetAssetRoot());
            assertEquals(uuid, layer.glyphBankUuid());
            assertArrayEquals(authored, Files.readAllBytes(support));
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, pack).status());
            assertArrayEquals(baseline, Files.readAllBytes(packed));

            var outputs = new LinkedHashMap<Path, byte[]>();
            for (String file :
                    List.of(
                            "assets.pa",
                            "asset_table.json",
                            "asset_table_metadata.json",
                            "preload.json")) {
                var path = project.resolve("build").resolve(file);
                outputs.put(path, Files.readAllBytes(path));
            }
            var commands = new PackerAssetCommands(service);
            assertTrue(commands.updateBuildParticipation(reopened, bank, false).successful());
            var failed = InstalledNativePacker.pack(service, pack);
            assertEquals(PackerOperationStatus.PARTIAL, failed.status());
            var diagnostic =
                    failed.diagnostics().stream()
                            .filter(d -> "SCENE_BANK_UNAVAILABLE".equals(d.code()))
                            .findFirst()
                            .orElseThrow();
            assertEquals(request, diagnostic.evidencePath());
            assertEquals(Map.of("bankUuid", uuid, "layer", 1), diagnostic.context());
            for (var output : outputs.entrySet())
                assertArrayEquals(output.getValue(), Files.readAllBytes(output.getKey()));
            assertTrue(commands.updateBuildParticipation(reopened, bank, true).successful());

            var originalRoot = project.resolve("assets/markers");
            var detached = Files.move(originalRoot, project.resolve("detached-bank"));
            var missing =
                    metadata.read(board, AssetFamily.SCENE_BANK)
                            .sceneBankMetadata()
                            .layerBindings()
                            .getFirst();
            assertEquals(uuid, missing.glyphBankUuid());
            assertTrue(missing.tilesetAssetRoot().isEmpty());
            assertTrue(
                    InstalledNativePacker.pack(service, pack).diagnostics().stream()
                            .anyMatch(d ->
                                    diagnostic.code().equals(d.code())
                                            && diagnostic.evidencePath().equals(d.evidencePath())
                                            && diagnostic.context().equals(d.context())));
            for (var output : outputs.entrySet())
                assertArrayEquals(output.getValue(), Files.readAllBytes(output.getKey()));
            Files.move(detached, originalRoot);
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, pack).status());
            assertArrayEquals(baseline, Files.readAllBytes(packed));
        }
    }

    @Test
    void atlasMoveAndExplicitCopyReplacementPreserveTheSceneCell() throws Exception {
        var catalog =
                new ProjectCatalogService(
                        project.getParent(), json, new ProjectLocalStudioSetupStore(json));
        var game = catalog.openProject(project);
        var bank = AssetReference.forAssetId(1);
        var root = project.resolve("assets/signals");
        var moon = LibraryPaletteEdits.read(json, root).getLast();
        var context = new PackerProjectContext(game.name(), project);
        var pack = new PackWorkspaceRequest(context);
        var board = project.resolve("assets/board");
        var support = board.resolve("scene-bank.studio.json");
        var request = board.resolve("scene-bank.pack-request.json");
        var data = project.resolve("build/assets.pa");
        byte[] baseline, authored;
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            var scene = board(game, service);
            var diamond =
                    workspace.artifacts(game, bank).stream()
                            .filter(g -> g.glyphIndex() == 1)
                            .findFirst()
                            .orElseThrow();
            paintDiamond(workspace, game, bank, scene.reference(), diamond, moon.id());
            authored = Files.readAllBytes(support);
            var cell = json.readTree(authored).at("/layers/0/tiles/0");
            assertEquals(diamond.identity().artifactId(), cell.path("artifact_id").textValue());
            assertFalse(cell.has("glyph_id"));
            assertEquals(cell, json.readTree(request.toFile()).at("/layers/0/tiles/0"));
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, pack).status());
            baseline = Files.readAllBytes(data);
            var positions =
                    json.readTree(root.resolve(StudioGlyphLayout.FILE).toFile()).path("slots");
            workspace.moveStudioGlyph(
                    game,
                    bank,
                    diamond.identity().artifactId(),
                    positions.path(diamond.identity().artifactId()).intValue(),
                    9);
        }
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var reopened = catalog.openProject(project);
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, pack).status());
            assertArrayEquals(baseline, Files.readAllBytes(data));
            assertArrayEquals(authored, Files.readAllBytes(support));
            var manifest = json.readTree(root.resolve("asset.json").toFile());
            var arrow = manifest.path("artifacts").get(0);
            var diamond = manifest.path("artifacts").get(1);
            String original = diamond.path("artifact_id").asText();
            String arrowId = arrow.path("artifact_id").asText();
            String arrowPath = arrow.path("file").asText();
            String diamondPath = diamond.path("file").asText();
            String copyPath = "copy-diamond.png";
            String copyId =
                    "art-"
                            + UUID.nameUUIDFromBytes(copyPath.getBytes(StandardCharsets.UTF_8))
                                    .toString()
                                    .replace("-", "");
            var before = Map.of(arrowId, 0, original, 9);
            var withCopy = Map.of(arrowId, 0, original, 9, copyId, 10);
            commit(
                    workspace,
                    reopened,
                    new AssetBatches.EditGlyphAtlas(
                            "copy",
                            bank,
                            List.of(arrowPath, diamondPath, copyPath),
                            Map.of(copyPath, diamondPath),
                            before,
                            withCopy));
            assertEquals(-1L, Files.mismatch(root.resolve(diamondPath), root.resolve(copyPath)));
            var remove =
                    new AssetBatches.EditGlyphAtlas(
                            "remove",
                            bank,
                            List.of(arrowPath, copyPath),
                            Map.of(),
                            withCopy,
                            Map.of(arrowId, 0, copyId, 10));
            var revision = workspace.revision(reopened);
            var preview =
                    workspace.preview(
                            reopened,
                            null,
                            UUID.randomUUID().toString(),
                            new AssetBatches.Request(
                                    revision, List.of(remove), List.of(), List.of()));
            assertFalse(preview.canCommit());
            assertEquals(1, preview.affectedReferences().size());
            var use = preview.affectedReferences().getFirst();
            assertEquals(original, use.target().artifactId());
            assertTrue(use.location().endsWith("board/scene-bank.studio.json#/layers/0/tiles/0"));
            assertEquals(revision, workspace.revision(reopened));
            assertArrayEquals(authored, Files.readAllBytes(support));

            var staleRequest = Files.readAllBytes(request);
            var manifestBeforeReview = Files.readAllBytes(root.resolve("asset.json"));
            var replacement =
                    new AssetBatches.Rebind(
                            use.target(), new AssetBatches.Artifact(bank, copyId), List.of(use));
            var accepted =
                    workspace.preview(
                            reopened,
                            null,
                            UUID.randomUUID().toString(),
                            new AssetBatches.Request(
                                    revision, List.of(remove), List.of(replacement), List.of()));
            assertTrue(accepted.canCommit(), accepted.diagnostics().toString());
            assertEquals(revision, workspace.revision(reopened));
            assertArrayEquals(manifestBeforeReview, Files.readAllBytes(root.resolve("asset.json")));
            assertArrayEquals(authored, Files.readAllBytes(support));
            assertTrue(
                    workspace
                            .commit(
                                    reopened,
                                    null,
                                    UUID.randomUUID().toString(),
                                    accepted.batchId(),
                                    revision)
                            .applied());
            var saved = json.readTree(support.toFile()).at("/layers/0/tiles/0");
            assertEquals(copyId, saved.path("artifact_id").textValue());
            assertFalse(saved.has("glyph_id"));
            assertEquals(moon.id(), saved.path("palette_ref").textValue());
            assertEquals(saved, json.readTree(request.toFile()).at("/layers/0/tiles/0"));
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, pack).status());
            var bytes = Files.readAllBytes(data);
            assertPackedDiamond(bytes, 1);

            var repairedRequest = Files.readAllBytes(request);
            Files.write(request, staleRequest);
            var blocked = InstalledNativePacker.pack(service, pack);
            assertEquals(PackerOperationStatus.PARTIAL, blocked.status());
            assertTrue(
                    blocked.diagnostics().stream()
                            .anyMatch(d ->
                                    "SCENE_GLYPH_UNAVAILABLE".equals(d.code())
                                            && original.equals(d.context().get("artifactId"))
                                            && d.message().contains("cell (0,0)")));
            assertArrayEquals(bytes, Files.readAllBytes(data));
            Files.write(request, repairedRequest);
        }
    }

    @Test
    void sceneCellKeepsItsAuthoredPaletteThroughRenameSuspensionAndReopen() throws Exception {
        var catalog =
                new ProjectCatalogService(
                        project.getParent(), json, new ProjectLocalStudioSetupStore(json));
        var game = catalog.openProject(project);
        var bank = AssetReference.forAssetId(1);
        var root = project.resolve("assets/signals");
        var night = LibraryPaletteEdits.read(json, root).getLast();
        var context = new PackerProjectContext(game.name(), project);
        var pack = new PackWorkspaceRequest(context);
        var board = project.resolve("assets/board");
        var support = board.resolve("scene-bank.studio.json");
        var request = board.resolve("scene-bank.pack-request.json");
        var data = project.resolve("build/assets.pa");
        byte[] authored;
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            var scene = board(game, service);
            var diamond =
                    workspace.artifacts(game, bank).stream()
                            .filter(g -> g.glyphIndex() == 1)
                            .findFirst()
                            .orElseThrow();
            paintDiamond(workspace, game, bank, scene.reference(), diamond, night.id());
            authored = Files.readAllBytes(support);
            var saved = json.readTree(authored).at("/layers/0/tiles/0");
            assertEquals(night.id(), saved.path("palette_ref").textValue());
            assertFalse(saved.has("palette_id"));
            assertEquals(saved, json.readTree(request.toFile()).at("/layers/0/tiles/0"));
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, pack).status());
            commit(
                    workspace,
                    game,
                    new AssetBatches.EditGlyphPalette(
                            "rename",
                            bank,
                            night.id(),
                            "Lunar",
                            night.colors(),
                            true,
                            night.scheme()));
        }
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var reopened = catalog.openProject(project);
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            var metadata = new AssetStudioMetadataService(json);
            var cell =
                    metadata.read(board, AssetFamily.SCENE_BANK)
                            .sceneBankMetadata()
                            .layerBindings()
                            .getFirst()
                            .tiles()
                            .getFirst();
            var choice =
                    metadata.scenePalettes(root).stream()
                            .filter(p -> p.id().equals(cell.paletteRef()))
                            .findFirst()
                            .orElseThrow();
            assertEquals("Lunar", choice.name());
            assertTrue(choice.published());
            var baseline = Files.readAllBytes(data);
            commit(
                    workspace,
                    reopened,
                    new AssetBatches.EditGlyphPalette(
                            "suspend",
                            bank,
                            night.id(),
                            "Lunar",
                            night.colors(),
                            false,
                            night.scheme()));
            commit(
                    workspace,
                    reopened,
                    new AssetBatches.EditGlyphPalette(
                            "dawn",
                            bank,
                            UUID.randomUUID().toString(),
                            "Dawn",
                            night.colors(),
                            true,
                            night.scheme()));
            var choices = metadata.scenePalettes(root);
            assertTrue(
                    choices.stream()
                            .anyMatch(p ->
                                    p.id().equals(cell.paletteRef())
                                            && p.name().equals("Lunar")
                                            && !p.published()));
            assertTrue(choices.stream().anyMatch(p -> p.name().equals("Dawn") && p.published()));
            var blocked = InstalledNativePacker.pack(service, pack);
            assertEquals(PackerOperationStatus.PARTIAL, blocked.status());
            assertTrue(
                    blocked.diagnostics().stream()
                            .anyMatch(d ->
                                    "SCENE_PALETTE_UNAVAILABLE".equals(d.code())
                                            && night.id().equals(d.context().get("paletteRef"))
                                            && request.equals(d.evidencePath())));
            assertArrayEquals(baseline, Files.readAllBytes(data));
            commit(
                    workspace,
                    reopened,
                    new AssetBatches.EditGlyphPalette(
                            "restore",
                            bank,
                            night.id(),
                            "Lunar",
                            night.colors(),
                            true,
                            night.scheme()));
            var restored = InstalledNativePacker.pack(service, pack);
            assertEquals(PackerOperationStatus.SUCCESS, restored.status(), restored.summary());
            assertArrayEquals(authored, Files.readAllBytes(support));
            var bytes = Files.readAllBytes(data);
            assertPackedDiamond(bytes, 1);
        }
    }

    private void assertPackedDiamond(byte[] bytes, int expectedGlyph) throws Exception {
        assertPackedDiamond(bytes, expectedGlyph, 1);
    }

    private void assertPackedDiamond(byte[] bytes, int expectedGlyph, int expectedPalette)
            throws Exception {
        int payload =
                Math.toIntExact(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getLong(12));
        var table = json.readTree(project.resolve("build/asset_table.json").toFile());
        var map =
                StreamSupport.stream(table.spliterator(), false)
                        .filter(row -> "TILEMAP".equals(row.path("bank_type").asText()))
                        .findFirst()
                        .orElseThrow();
        // The TMAP header and first layer header precede the four-byte cell record.
        int firstCell = payload + map.path("offset").intValue() + 12 + 32;
        assertEquals(1, bytes[firstCell]);
        int paletteId = Byte.toUnsignedInt(bytes[firstCell + 1]);
        int glyphId =
                Short.toUnsignedInt(
                        ByteBuffer.wrap(bytes)
                                .order(ByteOrder.LITTLE_ENDIAN)
                                .getShort(firstCell + 2));
        assertEquals(expectedPalette, paletteId);
        assertEquals(expectedGlyph, glyphId);
        assertEquals(0x8de3ffff, colorAtCenter(bytes, glyphId, paletteId));
    }

    @Test
    void sceneRequiresAPublishedPaletteAndRecoversWhenItsSlotReturns() throws Exception {
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        var bank = AssetReference.forAssetId(1);
        var bankRoot = project.resolve("assets/signals");
        var palettes = LibraryPaletteEdits.read(json, bankRoot);
        var original = palettes.getFirst();
        var night = palettes.getLast();
        var dawnColors = List.of(0L, 0x123456ffL, 0xaabbccffL);
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var workspace = new FileAssetBatchWorkspace(json, service, ignored -> null);
            commit(
                    workspace,
                    game,
                    new AssetBatches.EditGlyphPalette(
                            "publish",
                            bank,
                            UUID.randomUUID().toString(),
                            "Dawn",
                            dawnColors,
                            true,
                            night.scheme()));
            var scene = board(game, service);
            writeScene(game, service, scene.root(), 1, 1);
            var scenePath = scene.root().resolve("scene-bank.pack-request.json");
            var sceneRequest = Files.readAllBytes(scenePath);
            var context = new PackerProjectContext(game.name(), project);
            var pack = new PackWorkspaceRequest(context);
            var initial = InstalledNativePacker.pack(service, pack);
            assertEquals(PackerOperationStatus.SUCCESS, initial.status(), initial.summary());
            var outputs = new LinkedHashMap<Path, byte[]>();
            for (var file :
                    List.of(
                            "assets.pa",
                            "asset_table.json",
                            "asset_table_metadata.json",
                            "preload.json")) {
                var path = project.resolve("build").resolve(file);
                outputs.put(path, Files.readAllBytes(path));
            }

            // An external packer client can suspend the palette while the scene still uses it.
            var suspended =
                    new PackerAssetCommands(service)
                            .applyPaletteOverhauling(
                                    game,
                                    bank,
                                    List.of(
                                            Map.of(
                                                    "index",
                                                    0,
                                                    "rgba8888",
                                                    original.colors().stream()
                                                            .map(Long::intValue)
                                                            .toList()),
                                            Map.of(
                                                    "index",
                                                    2,
                                                    "rgba8888",
                                                    dawnColors.stream()
                                                            .map(Long::intValue)
                                                            .toList())));
            assertTrue(suspended.success(), suspended.errorMessage());
            var validation =
                    service.validatePackWorkspace(new ValidatePackWorkspaceRequest(context));
            var issue =
                    validation.assets().stream()
                            .flatMap(asset -> asset.diagnostics().stream())
                            .filter(d -> "SCENE_PALETTE_UNAVAILABLE".equals(d.code()))
                            .findFirst()
                            .orElseThrow();
            assertTrue(issue.blocking());
            assertEquals(scenePath, issue.evidencePath());
            assertEquals(
                    Map.of("assetId", 1, "layer", 1, "cell", 0, "paletteId", 1), issue.context());
            assertTrue(issue.message().contains("cell (0,0)"), issue.message());
            var blocked = InstalledNativePacker.pack(service, pack);
            assertEquals(PackerOperationStatus.PARTIAL, blocked.status());
            assertTrue(blocked.diagnostics().contains(issue));
            for (var output : outputs.entrySet())
                assertArrayEquals(output.getValue(), Files.readAllBytes(output.getKey()));

            commit(
                    workspace,
                    game,
                    new AssetBatches.EditGlyphPalette(
                            "restore",
                            bank,
                            night.id(),
                            night.name(),
                            night.colors(),
                            true,
                            night.scheme()));
            assertTrue(
                    service.validatePackWorkspace(new ValidatePackWorkspaceRequest(context))
                            .canPack());
            var restored = InstalledNativePacker.pack(service, pack);
            assertEquals(PackerOperationStatus.SUCCESS, restored.status(), restored.summary());
            assertArrayEquals(sceneRequest, Files.readAllBytes(scenePath));
            for (var output : outputs.entrySet())
                assertArrayEquals(output.getValue(), Files.readAllBytes(output.getKey()));
        }
    }

    @Test
    void onlyActiveCellsOnActiveLayersRequirePublishedSlots() throws Exception {
        var game =
                new ProjectCatalogService(
                                project.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(project);
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var scene = board(game, service);
            writeScene(game, service, scene.root(), 1, 1);
            var path = scene.root().resolve("scene-bank.pack-request.json");
            var request = json.readTree(path.toFile());
            var activeLayer = (ObjectNode) request.at("/layers/0");
            activeLayer.put("width", 2);
            var secondCell = activeLayer.withArray("tiles").addObject();
            secondCell
                    .put("active", false)
                    .put("glyph_id", 1)
                    .put("palette_id", 63)
                    .put("flip_x", false)
                    .put("flip_y", false);
            var disabledLayerCell = (ObjectNode) request.at("/layers/1/tiles/0");
            disabledLayerCell.put("active", true).put("palette_id", 63);
            json.writeValue(path.toFile(), request);
            var context = new PackerProjectContext(game.name(), project);
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, new PackWorkspaceRequest(context))
                            .status());

            secondCell.put("active", true);
            json.writeValue(path.toFile(), request);
            var validation =
                    service.validatePackWorkspace(new ValidatePackWorkspaceRequest(context));
            var issues =
                    validation.assets().stream()
                            .flatMap(asset -> asset.diagnostics().stream())
                            .toList();
            assertEquals(1, issues.size(), issues.toString());
            assertEquals("SCENE_PALETTE_UNAVAILABLE", issues.getFirst().code());
            assertEquals(
                    Map.of("assetId", 1, "layer", 1, "cell", 1, "paletteId", 63),
                    issues.getFirst().context());
            assertTrue(issues.getFirst().message().contains("cell (1,0)"));
        }
    }

    private AssetSummary board(ProjectReference game, PackerWorkspaceService service) {
        return new PackerAssetCatalog(service)
                .list(game, false).stream()
                        .filter(asset -> asset.root().equals(project.resolve("assets/board")))
                        .findFirst()
                        .orElseThrow();
    }

    private void writeScene(
            ProjectReference game,
            PackerWorkspaceService service,
            Path folder,
            int glyph,
            int palette)
            throws Exception {
        var layers = new ArrayList<AssetStudioSceneLayerBinding>();
        for (int i = 1; i <= 4; i++) {
            var tile =
                    i == 1
                            ? new AssetStudioSceneTile(true, glyph, palette, false, false)
                            : AssetStudioSceneTile.inactive(63);
            layers.add(
                    new AssetStudioSceneLayerBinding(
                            i == 1,
                            i,
                            "Layer " + i,
                            1,
                            1,
                            "board.tmx",
                            "signals",
                            1,
                            1,
                            tile.paletteId(),
                            List.of(tile)));
        }
        var scene =
                new AssetStudioSceneBankMetadata(
                        1, 1, 4, layers, folder.resolve("scene-bank.studio.json"));
        var result = new AssetStudioMetadataService(json).writeSceneBankMetadata(folder, scene);
        assertTrue(result.successful(), result.message());
        new SceneBankWorkflowService(new PackerAssetCatalog(service), json)
                .writeComposition(game, folder, scene);
    }

    @Test
    void historicalGlyphSlotsDoNotConsumeSheetCapacityAndDuplicatesBlockPacking() throws Exception {
        var path = project.resolve("assets/signals/asset.json");
        var manifest = (ObjectNode) json.readTree(path.toFile());
        var slots = manifest.withArray("glyph_slots");
        for (int i = slots.size(); i < 256; i++) slots.add("retired-" + i);
        json.writeValue(path.toFile(), manifest);
        var context = new PackerProjectContext("pong", project);
        var bank = p.packer.messages.AssetReference.forAssetId(1);
        var artifacts = manifest.path("artifacts");
        String first = artifacts.get(0).path("file").asText();
        String second = artifacts.get(1).path("file").asText();
        Files.copy(path.resolveSibling(first), path.resolveSibling("extra.png"));
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var pack = new PackWorkspaceRequest(context);
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, pack).status());
            var apply =
                    service.applyBankComposition(
                            new ApplyBankCompositionRequest(
                                    context, bank, List.of(second, first, "extra.png")));
            assertTrue(apply.success(), apply.errorMessage());
            var active = json.readTree(path.toFile()).path("artifacts");
            assertEquals(256, active.get(2).path("index").asInt());
            assertEquals(
                    PackerOperationStatus.SUCCESS,
                    InstalledNativePacker.pack(service, pack).status());
            byte[] published = Files.readAllBytes(project.resolve("build/assets.pa"));
            slots.set(1, slots.get(0));
            json.writeValue(path.toFile(), manifest);
            assertEquals(
                    PackerOperationStatus.PARTIAL,
                    InstalledNativePacker.pack(service, pack).status());
            assertArrayEquals(published, Files.readAllBytes(project.resolve("build/assets.pa")));
        }
    }

    private Map<String, Integer> glyphIds(
            FileAssetBatchWorkspace workspace, ProjectReference game, AssetReference bank) {
        return workspace.artifacts(game, bank).stream()
                .collect(
                        Collectors.toMap(
                                entry -> entry.identity().artifactId(),
                                entry -> entry.glyphIndex()));
    }

    private byte[] buildAssets(ProjectReference game, PackerWorkspaceService service)
            throws Exception {
        try (var workers = Executors.newSingleThreadExecutor()) {
            var shipper =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(null),
                                    service,
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(InstalledNativePacker.create(service, json))
                            .withManifestExecution(InstalledNativePacker.manifest());
            var result =
                    shipper.prepare(game, event -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(45, TimeUnit.SECONDS);
            assertTrue(result.success(), result.diagnostics().toString());
            return Files.readAllBytes(result.manifestPath().resolveSibling("assets.pa"));
        }
    }

    @Test
    void aMaterialEditAfterCaptureAppliesToTheNextPack() throws Exception {
        var material = project.resolve("assets/signals/glyph-material.json");
        var request = new PackWorkspaceRequest(new PackerProjectContext("pong", project));
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var baseline = InstalledNativePacker.pack(packer.workspaceService(), request);
            assertEquals(PackerOperationStatus.SUCCESS, baseline.status(), baseline.summary());
            byte[] baselineBytes = Files.readAllBytes(project.resolve("build/assets.pa"));
            Path installation =
                    Files.createDirectories(project.resolve(".studio/snapshot-test-cli"));
            Path executable = installation.resolve("prometeu");
            String actualCli =
                    Path.of(System.getProperty("studio.test.runtimeInstall"), "prometeu")
                            .toAbsolutePath()
                            .toString();
            String quotedMaterial = "'" + material.toString().replace("'", "'\\''") + "'";
            String quotedCli = "'" + actualCli.replace("'", "'\\''") + "'";
            Files.writeString(
                    executable,
                    "#!/bin/sh\nprintf '{}' > "
                            + quotedMaterial
                            + "\nexec "
                            + quotedCli
                            + " \"$@\"\n");
            assertTrue(executable.toFile().setExecutable(true));
            var settings =
                    new RuntimeSettingsStore() {
                        @Override
                        public String load() {
                            return installation.toString();
                        }

                        @Override
                        public void save(String value) {}
                    };
            var execution = new NativePackExecution(settings, json, packer.workspaceService());
            var first = execution.pack(request, null);
            assertEquals(PackerOperationStatus.SUCCESS, first.status(), first.summary());
            assertEquals("{}", Files.readString(material));
            var artifact = project.resolve("build/assets.pa");
            var published = Files.readAllBytes(artifact);
            assertArrayEquals(baselineBytes, published);
            var second = execution.pack(request, null);
            assertEquals(PackerOperationStatus.PARTIAL, second.status(), second.summary());
            assertArrayEquals(published, Files.readAllBytes(artifact));
        }
    }
}
