package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.*;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.app.compiler.*;
import p.studio.app.compiler.InstalledCompilerGateway;
import p.studio.app.lsp.InProcessLanguageWorkspace;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.app.runtime.HeadlessProcessGateway;
import p.studio.app.runtime.UnqualifiedHeadlessTestSession;
import p.studio.core.assets.*;
import p.studio.core.assets.FileImageLibrary;
import p.studio.core.assets.metadata.AssetStudioMetadataService;
import p.studio.core.assets.scene.SceneBankWorkflowService;
import p.studio.core.project.*;
import p.studio.core.session.*;
import p.studio.core.shipper.StudioShipperService;

/** Explicit process verification; uses the installed runtime and never builds or edits Runtime. */
@Tag("integration")
class GlyphBanksRuntimeTest {
    @TempDir Path temp;

    @Test
    void largeTilemapsKeepPartialAlphaAcrossCachedFrames() throws Exception {
        String install = System.getProperty("studio.test.runtimeInstall", "");
        assertFalse(install.isBlank(), "Supply -PstudioRuntimeInstall");
        for (int size : List.of(64, 128)) {
            var setup = new ProjectLocalStudioSetup(install, null);
            try (var fixture = new SmallAssetProject(temp.resolve("game" + size));
                    var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                var access = new ProjectAccessRegistry();
                var operations = new ExecutorOperationExecutor(workers);
                var catalog =
                        new ProjectCatalogService(
                                temp, fixture.json, new ProjectLocalStudioSetupStore(fixture.json));
                var budget =
                        new AssetBudgetInspection(
                                fixture.json, fixture.packer.workspaceService(), ignored -> setup);
                var disk =
                        new FileAssetBatchWorkspace(
                                fixture.json, fixture.packer.workspaceService(), budget::inspect);
                var authoring = new DefaultAssetAuthoringService(access, catalog, disk, operations);
                try (var language =
                                new InProcessLanguageWorkspace(
                                        null,
                                        null,
                                        catalog,
                                        new CompilerProjectKnowledge(access, catalog, fixture.json),
                                        fixture.json);
                        var factory =
                                new DefaultProjectSessionFactory(
                                        new ProjectLocalStudioStateStore(fixture.json),
                                        new ProjectLocalStudioSetupStore(fixture.json),
                                        language,
                                        access,
                                        operations,
                                        AutomationConnectionLifecycle.none(),
                                        AgentIntegrationPreparation.unavailable(),
                                        ignored -> Optional.empty(),
                                        ignored -> Optional.empty(),
                                        p -> Optional.of(new CompilerProjectSourceReader(p)),
                                        ignored -> Optional.empty())) {
                    factory.setGlyphBanks(session -> new ProjectGlyphBanks(session, authoring));
                    var session = factory.open(fixture.project);
                    var banks = session.glyphBanks().orElseThrow();
                    var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
                    for (int y = 0; y < size; y++)
                        for (int x = 0; x < size; x++) image.setRGB(x, y, 0x80ff0000);
                    image.setRGB(1, 0, 0);
                    var origin = temp.resolve("tile" + size + ".png");
                    ImageIO.write(image, "png", origin.toFile());
                    var images = session.images().orElseThrow();
                    var source = images.importPng(origin, size);
                    var crop = new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0);
                    source = images.saveCrops(source.id(), List.of(crop));
                    var bank =
                            banks.create(
                                    "tiles",
                                    source.id(),
                                    List.of(crop.id()),
                                    AssetStudioGlyphSpecialization.TILESET);
                    banks.include(bank.reference(), true);
                    assertTrue(
                            fixture.commands
                                    .updateContract(
                                            fixture.project,
                                            bank.reference(),
                                            true,
                                            "NONE",
                                            Map.of(),
                                            Map.of(
                                                    "tile_size",
                                                    size + "x" + size,
                                                    "specialization",
                                                    "tilemap"))
                                    .success());
                    fixture.scene("map", bank.reference(), true);
                    var sceneRoot = fixture.root.resolve("assets/map");
                    var sceneFile = sceneRoot.resolve("scene-bank.studio.json");
                    var document = fixture.json.readTree(sceneFile.toFile());
                    var layer = (ObjectNode) document.path("layers").get(0);
                    layer.put("enabled", true);
                    var cell = layer.putArray("tiles").addObject();
                    cell.put("active", true);
                    cell.put("glyph_id", 0);
                    cell.put("palette_id", 0);
                    cell.put("flip_x", false);
                    cell.put("flip_y", false);
                    fixture.json.writeValue(sceneFile.toFile(), document);
                    var metadata = new AssetStudioMetadataService(fixture.json);
                    new SceneBankWorkflowService(fixture.catalog, fixture.json)
                            .writeComposition(
                                    fixture.project,
                                    sceneRoot,
                                    metadata.read(sceneRoot, AssetFamily.SCENE_BANK)
                                            .sceneBankMetadata());
                    Files.writeString(
                            fixture.root.resolve("src/main.pbs"),
                            """
                            import { Composer } from @sdk:composer;
                            import { Color } from @core:color;
                            [Frame] fn frame() -> void {
                                Composer.set_background(Color.rgb(0, 0, 200));
                                Composer.bind_tilemap_bank(0);
                            }
                            """);
                    var shipper =
                            new StudioShipperService(
                                            InstalledCompilerGateway.create(null),
                                            fixture.packer.workspaceService(),
                                            fixture.json,
                                            operations)
                                    .withPackExecution(
                                            InstalledNativePacker.create(
                                                    fixture.packer.workspaceService(),
                                                    fixture.json))
                                    .withManifestExecution(InstalledNativePacker.manifest())
                                    .withAssetPreflight(budget);
                    var build =
                            shipper.prepare(fixture.project, ignored -> {})
                                    .completion()
                                    .toCompletableFuture()
                                    .get(45, TimeUnit.SECONDS);
                    assertTrue(build.success(), build.diagnostics().toString());
                    var frames =
                            UnqualifiedHeadlessTestSession.captureRepeated(
                                    fixture.json,
                                    Path.of(install),
                                    build.manifestPath().getParent(),
                                    fixture.root);
                    for (byte[] frame : frames) {
                        var rendered = ImageIO.read(new ByteArrayInputStream(frame));
                        assertEquals(
                                0xff800064,
                                rendered.getRGB(0, 0),
                                "partial alpha, tile size " + size);
                        assertEquals(
                                0xff0000c8,
                                rendered.getRGB(1, 0),
                                "transparent pixel, tile size " + size);
                        assertEquals(
                                0xff800064,
                                rendered.getRGB(size - 1, size - 1),
                                "last pixel, tile size " + size);
                    }
                    session.close();
                }
            }
        }
    }

    @Test
    void rectangularSpriteAndMixedUiBlendOverBackground() throws Exception {
        String install = System.getProperty("studio.test.runtimeInstall", "");
        assertFalse(install.isBlank(), "Supply -PstudioRuntimeInstall");
        var setup = new ProjectLocalStudioSetup(install, null);
        try (var fixture = new SmallAssetProject(temp.resolve("game"));
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var access = new ProjectAccessRegistry();
            var operations = new ExecutorOperationExecutor(workers);
            var catalog =
                    new ProjectCatalogService(
                            temp, fixture.json, new ProjectLocalStudioSetupStore(fixture.json));
            var budget =
                    new AssetBudgetInspection(
                            fixture.json, fixture.packer.workspaceService(), ignored -> setup);
            var disk =
                    new FileAssetBatchWorkspace(
                            fixture.json, fixture.packer.workspaceService(), budget::inspect);
            var authoring = new DefaultAssetAuthoringService(access, catalog, disk, operations);
            try (var language =
                            new InProcessLanguageWorkspace(
                                    null,
                                    null,
                                    catalog,
                                    new CompilerProjectKnowledge(access, catalog, fixture.json),
                                    fixture.json);
                    var factory =
                            new DefaultProjectSessionFactory(
                                    new ProjectLocalStudioStateStore(fixture.json),
                                    new ProjectLocalStudioSetupStore(fixture.json),
                                    language,
                                    access,
                                    operations,
                                    AutomationConnectionLifecycle.none(),
                                    AgentIntegrationPreparation.unavailable(),
                                    ignored -> Optional.empty(),
                                    ignored -> Optional.empty(),
                                    p -> Optional.of(new CompilerProjectSourceReader(p)),
                                    ignored -> Optional.empty())) {
                factory.setGlyphBanks(session -> new ProjectGlyphBanks(session, authoring));
                var session = factory.open(fixture.project);
                var banks = session.glyphBanks().orElseThrow();
                var image = new BufferedImage(48, 64, BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < 64; y++)
                    for (int x = 0; x < 48; x++)
                        image.setRGB(x, y, x < 32 ? 0x80ff0000 : 0xff00ff00);
                var origin = temp.resolve("rectangles.png");
                ImageIO.write(image, "png", origin.toFile());
                var crops =
                        List.of(
                                new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0, 32, 48),
                                new ImageLibrary.Crop(UUID.randomUUID().toString(), 32, 0, 16, 64));
                var images = session.images().orElseThrow();
                var source =
                        images.confirm(
                                images.preview(
                                        origin,
                                        null,
                                        new ImageLibrary.Recipe("png", 1, "free", 16, 16),
                                        crops));
                var sprite =
                        banks.create(
                                "sprite",
                                source.id(),
                                crops.stream().map(ImageLibrary.Crop::id).toList(),
                                AssetStudioGlyphSpecialization.SPRITES);
                var ui =
                        banks.create(
                                "ui",
                                source.id(),
                                crops.stream().map(ImageLibrary.Crop::id).toList(),
                                AssetStudioGlyphSpecialization.UI);
                for (var bank : List.of(sprite, ui)) {
                    banks.include(bank.reference(), true);
                    assertTrue(
                            fixture.commands
                                    .updateContract(
                                            fixture.project,
                                            bank.reference(),
                                            true,
                                            "NONE",
                                            Map.of(),
                                            Map.of(
                                                    "tile_size",
                                                    "16x16",
                                                    "specialization",
                                                    bank.specialization().packerValue()))
                                    .success());
                }
                Files.writeString(
                        fixture.root.resolve("src/main.pbs"),
                        """
                        import { Composer } from @sdk:composer;
                        import { Color } from @core:color;
                        [Frame] fn frame() -> void {
                            Composer.set_background(Color.rgb(0, 0, 200));
                            if Composer.emit_screen_sprite(0, 0, 10, 10, 0, 0, false, false, 0) != 0 { let fail = 1 / 0; }
                            if Composer.emit_screen_sprite(1, 0, 60, 10, 0, 0, false, false, 0) != 0 { let fail = 1 / 0; }
                            if Composer.emit_hud_glyph(1, 0, 0, 120, 10) != 0 { let fail = 1 / 0; }
                            if Composer.emit_hud_glyph(1, 1, 0, 170, 10) != 0 { let fail = 1 / 0; }
                        }
                        """);
                var shipper =
                        new StudioShipperService(
                                        InstalledCompilerGateway.create(null),
                                        fixture.packer.workspaceService(),
                                        fixture.json,
                                        operations)
                                .withPackExecution(
                                        InstalledNativePacker.create(
                                                fixture.packer.workspaceService(), fixture.json))
                                .withManifestExecution(InstalledNativePacker.manifest())
                                .withAssetPreflight(budget);
                var build =
                        shipper.prepare(fixture.project, ignored -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(45, TimeUnit.SECONDS);
                assertTrue(build.success(), build.diagnostics().toString());
                byte[] capture =
                        UnqualifiedHeadlessTestSession.capture(
                                fixture.json,
                                Path.of(install),
                                build.manifestPath().getParent(),
                                fixture.root);
                var rendered = ImageIO.read(new ByteArrayInputStream(capture));
                int background = 0xff0000c8, blended = 0xff800064, green = 0xff00ff00;
                assertEquals(blended, rendered.getRGB(10, 10));
                assertEquals(blended, rendered.getRGB(41, 57));
                assertEquals(background, rendered.getRGB(42, 57));
                assertEquals(background, rendered.getRGB(41, 58));
                assertEquals(green, rendered.getRGB(75, 73));
                assertEquals(background, rendered.getRGB(76, 73));
                assertEquals(blended, rendered.getRGB(151, 57));
                assertEquals(background, rendered.getRGB(152, 57));
                assertEquals(green, rendered.getRGB(185, 73));
                assertEquals(background, rendered.getRGB(186, 73));
                session.close();
            }
        }
    }

    @Test
    void specializedTilemapPublishesTwentyFourColorsToRuntime() throws Exception {
        String install = System.getProperty("studio.test.runtimeInstall", "");
        assertFalse(install.isBlank(), "Supply -PstudioRuntimeInstall");
        var setup = new ProjectLocalStudioSetup(install, null);
        try (var fixture = new SmallAssetProject(temp.resolve("game"));
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var access = new ProjectAccessRegistry();
            var operations = new ExecutorOperationExecutor(workers);
            var catalog =
                    new ProjectCatalogService(
                            temp, fixture.json, new ProjectLocalStudioSetupStore(fixture.json));
            var budget =
                    new AssetBudgetInspection(
                            fixture.json, fixture.packer.workspaceService(), ignored -> setup);
            var disk =
                    new FileAssetBatchWorkspace(
                            fixture.json, fixture.packer.workspaceService(), budget::inspect);
            var authoring = new DefaultAssetAuthoringService(access, catalog, disk, operations);
            try (var language =
                            new InProcessLanguageWorkspace(
                                    null,
                                    null,
                                    catalog,
                                    new CompilerProjectKnowledge(access, catalog, fixture.json),
                                    fixture.json);
                    var factory =
                            new DefaultProjectSessionFactory(
                                    new ProjectLocalStudioStateStore(fixture.json),
                                    new ProjectLocalStudioSetupStore(fixture.json),
                                    language,
                                    access,
                                    operations,
                                    AutomationConnectionLifecycle.none(),
                                    AgentIntegrationPreparation.unavailable(),
                                    ignored -> Optional.empty(),
                                    ignored -> Optional.empty(),
                                    p -> Optional.of(new CompilerProjectSourceReader(p)),
                                    ignored -> Optional.empty())) {
                factory.setGlyphBanks(session -> new ProjectGlyphBanks(session, authoring));
                var session = factory.open(fixture.project);
                var banks = session.glyphBanks().orElseThrow();
                var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < 16; y++)
                    for (int x = 0; x < 16; x++) {
                        int color = (y * 16 + x) % 24;
                        image.setRGB(
                                x, y, 0xff000000 | (color * 10 << 16) | (color * 5 << 8) | color);
                    }
                var origin = temp.resolve("colors.png");
                ImageIO.write(image, "png", origin.toFile());
                var source = session.images().orElseThrow().importPng(origin, 16);
                var crop = new ImageLibrary.Crop(UUID.randomUUID().toString(), 0, 0);
                source = session.images().orElseThrow().saveCrops(source.id(), List.of(crop));
                var bank =
                        banks.create(
                                "colors",
                                source.id(),
                                List.of(crop.id()),
                                AssetStudioGlyphSpecialization.TILESET);
                banks.include(bank.reference(), true);
                assertTrue(
                        fixture.commands
                                .updateContract(
                                        fixture.project,
                                        bank.reference(),
                                        true,
                                        "NONE",
                                        Map.of(),
                                        Map.of("tile_size", "16x16", "specialization", "tilemap"))
                                .success());
                assertEquals(
                        "tilemap",
                        fixture.json
                                .readTree(bank.root().resolve("asset.json").toFile())
                                .at("/output/metadata/specialization")
                                .asText());
                var palette = banks.palettes(bank.reference()).getFirst().colors();
                assertEquals(24, palette.size());
                assertEquals(0xe67317ffL, palette.get(23));
                fixture.scene("map", bank.reference(), true);
                var sceneRoot = fixture.root.resolve("assets/map");
                var sceneFile = sceneRoot.resolve("scene-bank.studio.json");
                var document = fixture.json.readTree(sceneFile.toFile());
                var layer = (ObjectNode) document.path("layers").get(0);
                layer.put("enabled", true);
                var cell = layer.putArray("tiles").addObject();
                cell.put("active", true);
                cell.put("glyph_id", 0);
                cell.put("palette_id", 0);
                cell.put("flip_x", false);
                cell.put("flip_y", false);
                fixture.json.writeValue(sceneFile.toFile(), document);
                var metadata = new AssetStudioMetadataService(fixture.json);
                new SceneBankWorkflowService(fixture.catalog, fixture.json)
                        .writeComposition(
                                fixture.project,
                                sceneRoot,
                                metadata.read(sceneRoot, AssetFamily.SCENE_BANK)
                                        .sceneBankMetadata());
                Files.writeString(
                        fixture.root.resolve("src/main.pbs"),
                        "import { Composer } from @sdk:composer;\n[Frame] fn frame() -> void { Composer.bind_tilemap_bank(0); }\n");
                var shipper =
                        new StudioShipperService(
                                        InstalledCompilerGateway.create(null),
                                        fixture.packer.workspaceService(),
                                        fixture.json,
                                        operations)
                                .withPackExecution(
                                        InstalledNativePacker.create(
                                                fixture.packer.workspaceService(), fixture.json))
                                .withManifestExecution(InstalledNativePacker.manifest())
                                .withAssetPreflight(budget);
                var build =
                        shipper.prepare(fixture.project, ignored -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(45, TimeUnit.SECONDS);
                assertTrue(build.success(), build.diagnostics().toString());
                byte[] capture =
                        UnqualifiedHeadlessTestSession.capture(
                                fixture.json,
                                Path.of(install),
                                build.manifestPath().getParent(),
                                fixture.root);
                var rendered = ImageIO.read(new ByteArrayInputStream(capture));
                assertEquals(
                        image.getRGB(7, 1),
                        rendered.getRGB(7, 1),
                        "palette entry 23 must survive packing and runtime rendering");
                session.close();
            }
        }
    }

    @Test
    void libraryToMapReorderReimportAndMoveKeepTheObservedCellAndAssetIdentity() throws Exception {
        String install = System.getProperty("studio.test.runtimeInstall", "");
        assertFalse(install.isBlank(), "Supply -PstudioRuntimeInstall");
        var setup = new ProjectLocalStudioSetup(install, null);
        try (var fixture = new SmallAssetProject(temp.resolve("game"));
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var access = new ProjectAccessRegistry();
            var operations = new ExecutorOperationExecutor(workers);
            var catalog =
                    new ProjectCatalogService(
                            temp, fixture.json, new ProjectLocalStudioSetupStore(fixture.json));
            var budget =
                    new AssetBudgetInspection(
                            fixture.json, fixture.packer.workspaceService(), ignored -> setup);
            var disk =
                    new FileAssetBatchWorkspace(
                            fixture.json, fixture.packer.workspaceService(), budget::inspect);
            var authoring = new DefaultAssetAuthoringService(access, catalog, disk, operations);
            try (var language =
                            new InProcessLanguageWorkspace(
                                    null,
                                    null,
                                    catalog,
                                    new CompilerProjectKnowledge(access, catalog, fixture.json),
                                    fixture.json);
                    var factory =
                            new DefaultProjectSessionFactory(
                                    new ProjectLocalStudioStateStore(fixture.json),
                                    new ProjectLocalStudioSetupStore(fixture.json),
                                    language,
                                    access,
                                    operations,
                                    AutomationConnectionLifecycle.none(),
                                    AgentIntegrationPreparation.unavailable(),
                                    ignored -> Optional.empty(),
                                    ignored -> Optional.empty(),
                                    p -> Optional.of(new CompilerProjectSourceReader(p)),
                                    ignored -> Optional.empty())) {
                factory.setGlyphBanks(session -> new ProjectGlyphBanks(session, authoring));
                var session = factory.open(fixture.project);
                var banks = session.glyphBanks().orElseThrow();
                var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < 32; y++)
                    for (int x = 0; x < 32; x++)
                        image.setRGB(x, y, x < 16 ? 0xff207040 : 0xffa07030);
                var origin = temp.resolve("floresta.png");
                ImageIO.write(image, "png", origin.toFile());
                var source = session.images().orElseThrow().importPng(origin, 16);
                var crops = new ArrayList<ImageLibrary.Crop>();
                for (int y = 0; y < 2; y++)
                    for (int x = 0; x < 2; x++)
                        crops.add(new ImageLibrary.Crop(UUID.randomUUID().toString(), x, y));
                source = session.images().orElseThrow().saveCrops(source.id(), crops);
                var bank =
                        banks.create(
                                "forest",
                                source.id(),
                                crops.stream().map(ImageLibrary.Crop::id).toList(),
                                AssetStudioGlyphSpecialization.TILESET);
                var garden =
                        banks.create(
                                "garden",
                                source.id(),
                                List.of(crops.getFirst().id()),
                                AssetStudioGlyphSpecialization.SPRITES);
                banks.include(bank.reference(), true);
                assertTrue(
                        fixture.commands
                                .updateContract(
                                        fixture.project,
                                        bank.reference(),
                                        true,
                                        "NONE",
                                        Map.of(),
                                        Map.of("tile_size", "16x16", "specialization", "tilemap"))
                                .success());
                var scene = fixture.scene("map", bank.reference(), true);
                var sceneRoot = fixture.root.resolve("assets/map");
                var sceneFile = sceneRoot.resolve("scene-bank.studio.json");
                var document = fixture.json.readTree(sceneFile.toFile());
                var layer = (ObjectNode) document.path("layers").get(0);
                layer.put("enabled", true);
                var cell = layer.putArray("tiles").addObject();
                cell.put("active", true);
                cell.put("glyph_id", 0);
                cell.put("palette_id", 0);
                cell.put("flip_x", false);
                cell.put("flip_y", false);
                fixture.json.writeValue(sceneFile.toFile(), document);
                var metadata = new AssetStudioMetadataService(fixture.json);
                new SceneBankWorkflowService(fixture.catalog, fixture.json)
                        .writeComposition(
                                fixture.project,
                                sceneRoot,
                                metadata.read(sceneRoot, AssetFamily.SCENE_BANK)
                                        .sceneBankMetadata());
                String code =
                        "import { Composer } from @sdk:composer;\n// assets.glyphs.forest is a comment\n[Frame] fn frame() -> void { let bank = assets.glyphs.forest; Composer.bind_tilemap_bank(0); }\n";
                Files.writeString(fixture.root.resolve("src/main.pbs"), code);
                var shipper =
                        new StudioShipperService(
                                        InstalledCompilerGateway.create(null),
                                        fixture.packer.workspaceService(),
                                        fixture.json,
                                        operations)
                                .withPackExecution(
                                        InstalledNativePacker.create(
                                                fixture.packer.workspaceService(), fixture.json))
                                .withManifestExecution(InstalledNativePacker.manifest())
                                .withAssetPreflight(budget);
                var evidence = new ArrayList<Map<String, Object>>();
                var before = frame(fixture, shipper, setup, "before", evidence);
                assertEquals(0xff207040, before.getRGB(0, 0));
                var entries = banks.entries(bank.reference());
                var order = new ArrayList<>(entries);
                Collections.reverse(order);
                banks.reorder(
                        bank.reference(), order.stream().map(GlyphBanks.Entry::path).toList());
                var reordered = frame(fixture, shipper, setup, "reordered", evidence);
                assertEquals(before.getRGB(0, 0), reordered.getRGB(0, 0));
                image.setRGB(0, 0, 0xff444444);
                ImageIO.write(
                        image, "png", session.images().orElseThrow().origin(source.id()).toFile());
                var unchanged = frame(fixture, shipper, setup, "original-edited", evidence);
                assertEquals(0xff207040, unchanged.getRGB(0, 0));
                banks.reimport(source.id());
                var repainted = frame(fixture, shipper, setup, "reimported", evidence);
                assertEquals(0xff444444, repainted.getRGB(0, 0));
                Files.delete(origin);
                assertEquals(
                        0xff444444,
                        new FileImageLibrary(fixture.root, path -> () -> {})
                                .list()
                                .getFirst()
                                .bitmap()
                                .argb(0, 0));
                var offline = frame(fixture, shipper, setup, "offline", evidence);
                assertEquals(0xff444444, offline.getRGB(0, 0));
                String uuid =
                        authoring.catalog(fixture.root, null).stream()
                                .filter(a -> a.reference().equals(bank.reference()))
                                .findFirst()
                                .orElseThrow()
                                .assetUuid();
                banks.move(bank.reference(), "maps/forest");
                var moved = frame(fixture, shipper, setup, "moved", evidence);
                assertEquals(repainted.getRGB(0, 0), moved.getRGB(0, 0));
                assertEquals(
                        uuid,
                        authoring.catalog(fixture.root, null).stream()
                                .filter(a -> a.reference().equals(bank.reference()))
                                .findFirst()
                                .orElseThrow()
                                .assetUuid());
                Path output = Path.of("build/asset-authoring-qualification/glyph-runtime");
                Files.createDirectories(output);
                fixture.json
                        .writerWithDefaultPrettyPrinter()
                        .writeValue(
                                output.resolve("evidence.json").toFile(),
                                Map.of(
                                        "stages",
                                        evidence,
                                        "bank",
                                        bank.reference(),
                                        "bankUuid",
                                        uuid,
                                        "entriesBefore",
                                        entries,
                                        "entriesAfter",
                                        banks.entries(bank.reference()),
                                        "gardenEntries",
                                        banks.entries(garden.reference()),
                                        "cell",
                                        List.of(0, 0),
                                        "layer",
                                        1));
                session.close();
            }
        }
    }

    private BufferedImage frame(
            SmallAssetProject fixture,
            StudioShipperService shipper,
            ProjectLocalStudioSetup setup,
            String stage,
            List<Map<String, Object>> evidence)
            throws Exception {
        var build =
                shipper.prepare(fixture.project, ignored -> {})
                        .completion()
                        .toCompletableFuture()
                        .get(45, TimeUnit.SECONDS);
        assertTrue(build.success(), build.diagnostics().toString());
        var runtime =
                new HeadlessProcessGateway(fixture.json, ignored -> setup)
                        .boot(fixture.project, stage, build);
        try {
            var result = runtime.advance(2, ignored -> {});
            assertEquals(AutomationOutcome.Kind.SUCCEEDED, result.kind(), result.toString());
            assertNotNull(result.capture());
            var image = ImageIO.read(new ByteArrayInputStream(result.capture().png()));
            Path output = Path.of("build/asset-authoring-qualification/glyph-runtime");
            Files.createDirectories(output);
            Files.write(output.resolve(stage + ".png"), result.capture().png());
            Files.copy(
                    build.manifestPath(),
                    output.resolve(stage + "-manifest.json"),
                    StandardCopyOption.REPLACE_EXISTING);
            evidence.add(
                    Map.of(
                            "stage",
                            stage,
                            "manifest",
                            build.manifestPath().toString(),
                            "pixel0",
                            Integer.toUnsignedLong(image.getRGB(0, 0)),
                            "build",
                            build.summary()));
            return image;
        } finally {
            runtime.shutdown().toCompletableFuture().get(7, TimeUnit.SECONDS);
        }
    }
}
