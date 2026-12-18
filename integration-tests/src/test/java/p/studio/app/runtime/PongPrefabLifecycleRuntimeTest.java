package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.studio.api.automation.AutomationOutcome;
import p.studio.api.automation.TaskTools;
import p.studio.api.project.EditorScene;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ScenePlayComposition;
import p.studio.app.GameProjectFixture;
import p.studio.app.assets.AssetBudgetInspection;
import p.studio.app.assets.AssetCapacityProfiles;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.compiler.InstalledCompilerGateway;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectPrefabFiles;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.core.project.ScenePlayCompositionFiles;
import p.studio.core.runtime.HeadlessGateway;
import p.studio.core.shipper.StudioShipperService;

@Tag("integration")
class PongPrefabLifecycleRuntimeTest {
    private static final int MINT = 0xff4dedcd;
    private static final int CORAL = 0xffff8477;
    private static final int COURT = 0xff0d1728;
    private static final EditorScene.PropertyKey TINT =
            new EditorScene.PropertyKey("PaddleActor", "side");
    @TempDir Path root;
    private EditorScene arena;

    @BeforeEach
    void copyPong() throws Exception {
        GameProjectFixture.copy(Path.of(System.getProperty("studio.test.pong")), root);
        arena =
                ProjectSceneFiles.list(root).stream()
                        .filter(scene -> scene.name().equals("Pong"))
                        .findFirst()
                        .orElseThrow();
    }

    private EditorScene.GameObject rootObject(String id) {
        return arena.load().stream()
                .filter(object -> object.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    private static EditorScene.Transform position(int x, int y) {
        return new EditorScene.Transform(x, y, 0, 1, 1);
    }

    @Test
    void detachedLocalBehaviourStopsDrawingAfterRebuild() throws Exception {
        var local = arena.add(null, "local", "Extra paddle").getLast();
        arena.edit(local, local.name(), position(80, 90));
        arena.attach("local", "PaddleActor");
        play(session -> assertEquals(MINT, awaitCourt(session).getRGB(80, 90)));
        arena.detach("local", "PaddleActor");
        play(session -> {
            var frame = awaitCourt(session);
            assertEquals(COURT, frame.getRGB(80, 90));
            assertEquals(MINT, frame.getRGB(42, 182));
        });
    }

    @Test
    void sourceAttachmentTakesPrecedenceAndRemovingItRestoresTheLocalValue() throws Exception {
        arena.add(null, "stand", "Stand");
        arena.add("stand", "blade", "Blade");
        var asset = arena.createPrefab("stand", "Stand with blade").getLast().prefab().asset();
        var copy = arena.instantiatePrefab(null, "copy", asset).getLast();
        arena.edit(copy, copy.name(), position(80, 90));
        var blade = copy.children().getFirst();
        var local = arena.attach(blade.id(), "PaddleActor").getLast().children().getFirst();
        arena.edit(local, local.name(), local.transform(), Map.of(TINT, 1));
        play(session -> assertEquals(CORAL, awaitCourt(session).getRGB(80, 90)));

        var source = arena.attachToPrefab(asset, "blade", "PaddleActor").children().getFirst();
        arena.editPrefab(asset, source, source.name(), source.transform(), Map.of(TINT, 0));
        var resolved = rootObject("copy").children().getFirst();
        assertEquals(List.of("PaddleActor"), resolved.behaviours());
        assertEquals(List.of("PaddleActor"), resolved.instanceBehaviours());
        assertThrows(
                IllegalStateException.class,
                () -> arena.edit(local, local.name(), local.transform(), Map.of(TINT, 1)));
        play(session -> assertEquals(MINT, awaitCourt(session).getRGB(80, 90)));
        arena.setInheritedBehaviourRemoved(resolved, "PaddleActor", true);
        assertTrue(rootObject("copy").children().getFirst().behaviours().isEmpty());
        arena.setInheritedBehaviourRemoved(
                rootObject("copy").children().getFirst(), "PaddleActor", false);
        new ProjectPrefabFiles(root).open(asset).detach("blade", "PaddleActor");
        var restored = rootObject("copy").children().getFirst();
        assertTrue(restored.instanceOwns("PaddleActor"));
        assertEquals(1, restored.properties().get(TINT).value());
        play(session -> assertEquals(CORAL, awaitCourt(session).getRGB(80, 90)));
    }

    @Test
    void removedPrefabPaddleCanBeRestoredAfterEditingItsSource() throws Exception {
        var prefab = rootObject("player").prefab().asset();
        var extra = arena.instantiatePrefab(null, "extra", prefab).getLast();
        arena.edit(extra, extra.name(), position(80, 90));
        arena.setInheritedBehaviourRemoved(rootObject("extra"), "PaddleActor", true);
        var source = arena.loadPrefab(prefab);
        arena.editPrefab(prefab, source, source.name(), source.transform(), Map.of(TINT, 1));
        play(session -> {
            var frame = awaitCourt(session);
            assertEquals(CORAL, frame.getRGB(42, 182));
            assertEquals(COURT, frame.getRGB(80, 90));
        });
        arena.setInheritedBehaviourRemoved(rootObject("extra"), "PaddleActor", false);
        play(session -> assertEquals(CORAL, awaitCourt(session).getRGB(80, 90)));
    }

    @Test
    void prefabEditReachesInstancesAndClearingAnOverrideRestoresInheritance() throws Exception {
        var prefab = rootObject("player").prefab().asset();
        var extra = arena.instantiatePrefab(null, "extra", prefab).getLast();
        arena.edit(extra, extra.name(), position(80, 90));
        arena.edit(rootObject("cpu"), "CPU paddle", position(590, 182), Map.of(TINT, 0));
        var source = arena.loadPrefab(prefab);
        arena.editPrefab(prefab, source, source.name(), source.transform(), Map.of(TINT, 1));
        play(session -> {
            assertNotEquals(
                    CORAL, advance(session, 1).getRGB(42, 182), "Ready precedes the first blit");
            var frame = awaitCourt(session);
            assertEquals(CORAL, frame.getRGB(42, 182));
            assertEquals(CORAL, frame.getRGB(80, 90));
            assertEquals(MINT, frame.getRGB(590, 182));
        });
        var cpu = rootObject("cpu");
        assertEquals(1, cpu.properties().get(TINT).inheritedValue());
        arena.edit(cpu, cpu.name(), cpu.transform(), Map.of(), Set.of(TINT));
        play(session -> assertEquals(CORAL, awaitCourt(session).getRGB(590, 182)));
    }

    @Test
    void liveParentMovesTheWholePaddleAtItsAccumulatedWorldPosition() throws Exception {
        addProbe("MoveParent");
        var parent = arena.add(null, "parent", "Moving support").getLast();
        arena.edit(parent, parent.name(), position(160, 120));
        arena.attach("parent", "MoveParent");
        var prefab = rootObject("player").prefab().asset();
        var child =
                arena.instantiatePrefab("parent", "probe-paddle", prefab)
                        .getLast()
                        .children()
                        .getFirst();
        arena.edit(child, child.name(), position(-39, -29));
        play(session -> {
            var first = awaitCourt(session);
            assertEquals(MINT, first.getRGB(121, 91));
            var paddle = first.getRGB(119, 91, 10, 39, null, 0, 10);
            var moved = advance(session, 1);
            assertEquals(COURT, moved.getRGB(121, 91));
            assertArrayEquals(paddle, moved.getRGB(59, 161, 10, 39, null, 0, 10));
            var accumulated = advance(session, 1);
            assertArrayEquals(paddle, accumulated.getRGB(60, 160, 10, 39, null, 0, 10));
            assertEquals(CORAL, accumulated.getRGB(590, 182));
        });
    }

    @Test
    void localVec2DoesNotShadowTransitivelyImportedBuiltinTransform() throws Exception {
        addProbe("ShadowVec2");
        var object = arena.add(null, "shadow-vec2", "Shadow vector").getLast();
        arena.edit(object, object.name(), position(31, 47));
        arena.attach("shadow-vec2", "ShadowVec2");
        play(session -> assertEquals(MINT, awaitCourt(session).getRGB(100, 50)));
    }

    private void addProbe(String type) throws IOException {
        var module = Files.createDirectories(root.resolve("src/probes"));
        try (var source =
                Objects.requireNonNull(
                        getClass().getResourceAsStream("/arena-lifecycle/" + type + ".pbs"))) {
            Files.copy(source, module.resolve(type + ".pbs"));
        }
        Files.writeString(
                module.resolve("mod.barrel"),
                "pub struct " + type + ";\npub rom " + type + "Def;\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    @Test
    void playEntersOnCommandAndReloadsAFreshPongMatch() throws Exception {
        addProbe("MatchLoader");
        var host = ProjectSceneFiles.create(root, "Host");
        host.add(null, "loader", "Match loader");
        host.attach("loader", "MatchLoader");
        arena.setAutoEnter(false);
        ScenePlayCompositionFiles.save(
                root,
                new ScenePlayComposition(List.of()).change("Host", true).change("Pong", false));
        play(session -> {
            boolean hostReady = false;
            for (int i = 0; i < 120 && !hostReady; i++)
                hostReady = advance(session, 1).getRGB(0, 0) == 0xff000000;
            assertTrue(hostReady, "Host scene did not become active");
            for (int visit = 0; visit < 2; visit++) {
                press(session, "x");
                var ready = waitForPixel(session, 20, 0xff01c801);
                assertNotEquals(MINT, ready.getRGB(42, 182));
                var beforeEntry = press(session, "y");
                assertNotEquals(MINT, beforeEntry.getRGB(42, 182));
                var menu = advance(session, 1);
                assertEquals(MINT, menu.getRGB(42, 182));
                assertEquals(MINT, menu.getRGB(193, 159), "Fresh match opens its menu");
                var serve = press(session, "start");
                assertEquals(0xffffffff, serve.getRGB(317, 197));
                press(session, "b");
                waitForPixel(session, 20, 0xff0101c8);
            }
        });
    }

    @Test
    void manualReleaseStartsBlitOnlyPaddles() throws Exception {
        // Exercise the low-level release API in a disposable entry module.
        Files.writeString(root.resolve("src/mod.barrel"), "");
        Files.writeString(
                root.resolve("src/main.pbs"),
                """
                import { LiveScene } from @core:scene;
                import { load_live_scene } from @core:scene/bindings;
                declare struct MatchHolder(pub mut scene: optional LiveScene) {
                    ctor make() { this.scene = none; }
                }
                declare global holder: MatchHolder = new MatchHolder.make();
                declare global calls: int = 0;
                [Init] fn init() -> void { holder.scene = some(load_live_scene(assets.scenes.scene_pong, false)); }
                [Frame] fn frame() -> void {
                    if let arena = holder.scene { arena.advance_with_release(calls == 10); }
                    calls += 1;
                }
                """);
        play(session -> {
            assertNotEquals(MINT, advance(session, 10).getRGB(42, 182));
            assertNotEquals(MINT, advance(session, 1).getRGB(42, 182));
            assertEquals(MINT, advance(session, 1).getRGB(42, 182));
            assertEquals(MINT, advance(session, 60).getRGB(42, 182));
        });
    }

    @Test
    void loadsAndUnloadsIndependentInstancesOnDemand() throws Exception {
        exerciseComposition(false);
    }

    @Test
    void retrievesTheManualStartupInstanceWhileTheNextArenaRuns() throws Exception {
        exerciseComposition(true);
    }

    private void exerciseComposition(boolean initial) throws Exception {
        var mapper = new ObjectMapper();
        addProbe("Gate");
        arena.add(null, "gate", "Scene probe");
        var controller = arena.attach("gate", "Gate").getLast();
        arena.edit(
                controller,
                controller.name(),
                controller.transform(),
                Map.of(new EditorScene.PropertyKey("Gate", "lookup"), initial ? 1 : 0));
        var workshop = ProjectSceneFiles.create(root, "Oficina");
        workshop.setAutoEnter(false);
        var hud = ProjectSceneFiles.create(root, "Overlay");
        var indicator = hud.add(null, "indicator", "Independent paddle").getFirst();
        hud.edit(indicator, indicator.name(), position(540, 70));
        hud.attach(indicator.id(), "PaddleActor");
        // Both independently loaded instances acquire the Workshop glyph bank.
        Path room = Path.of(System.getProperty("studio.test.workshop")).resolve("assets/workshop");
        Path bank = Files.createDirectories(root.resolve("assets/room"));
        try (var sources = Files.list(room)) {
            for (var source : sources.toList())
                Files.copy(source, bank.resolve(source.getFileName()));
        }
        Path bankManifest = bank.resolve("asset.json");
        var metadata = (ObjectNode) mapper.readTree(bankManifest.toFile());
        metadata.withObjectProperty("preload").put("enabled", false);
        mapper.writeValue(bankManifest.toFile(), metadata);
        Path registry = root.resolve("assets/.prometeu/index.json");
        var index = (ObjectNode) mapper.readTree(registry.toFile());
        int bankId = index.required("next_asset_id").intValue();
        index.put("next_asset_id", bankId + 1);
        index.withArray("assets")
                .addObject()
                .put("asset_id", bankId)
                .put("asset_uuid", metadata.path("asset_uuid").asText())
                .put("root", "room")
                .put("included_in_build", true);
        mapper.writeValue(registry.toFile(), index);
        Path definition = root.resolve("scenes/Oficina.json");
        var data = (ObjectNode) mapper.readTree(definition.toFile());
        data.putArray("banks").addObject().put("asset", "assets.room").put("slot", 0);
        mapper.writeValue(definition.toFile(), data);

        var rows =
                new ScenePlayComposition(List.of())
                        .change("Pong", true)
                        .change("Oficina", initial)
                        .change("Overlay", true);
        if (!initial) rows = rows.move(1, 0); // First visible row is UNLOADED.
        ScenePlayCompositionFiles.save(root, rows);
        play(session -> {
            var active = awaitCourt(session);
            assertEquals(MINT, active.getRGB(42, 182));
            assertEquals(0xff070e1a, active.getRGB(100, 20));
            press(session, "start");
            waitForPixel(session, 100, 0xff01c801);
            assertEquals(
                    MINT,
                    waitForPixel(session, 540, 70, MINT).getRGB(540, 70),
                    "HUD runs while Oficina waits at Ready");
            assertEquals(0xff01c801, press(session, "a").getRGB(100, 20));
            assertEquals(0xffc80101, advance(session, 1).getRGB(100, 20));
            press(session, "x");
            waitForPixel(session, 120, 0xff01c801);
            assertEquals(0xff01c801, press(session, "y").getRGB(120, 20));
            assertEquals(0xffc80101, advance(session, 1).getRGB(120, 20));
            press(session, "b");
            var after = advance(session, 1);
            assertEquals(0xff0101c8, after.getRGB(100, 20));
            assertEquals(0xffc80101, after.getRGB(120, 20));
        });
    }

    private static BufferedImage press(HeadlessGateway.Session session, String button)
            throws Exception {
        session.call(TaskTools.HeadlessAction.SET_INPUT, Map.of(button, true));
        var image = advance(session, 1);
        session.call(TaskTools.HeadlessAction.CLEAR_INPUT, Map.of());
        return image;
    }

    private static BufferedImage waitForPixel(HeadlessGateway.Session session, int x, int color)
            throws Exception {
        return waitForPixel(session, x, 20, color);
    }

    private static BufferedImage waitForPixel(
            HeadlessGateway.Session session, int x, int y, int color) throws Exception {
        int observed = 0;
        for (int attempt = 0; attempt < 120; attempt++) {
            var image = advance(session, 1);
            observed = image.getRGB(x, y);
            if (observed == color) return image;
            assertNotEquals(0xffff00ff, observed, "Scene load failed");
        }
        throw new AssertionError(
                "Scene marker at (%d, %d) expected %08x, got %08x"
                        .formatted(x, y, color, observed));
    }

    @FunctionalInterface
    private interface PlayCheck {
        void run(HeadlessGateway.Session session) throws Exception;
    }

    private void play(PlayCheck check) throws Exception {
        var mapper = new ObjectMapper();
        var setup = new ProjectLocalStudioSetupStore(mapper);
        var project = new ProjectCatalogService(root.getParent(), mapper, setup).openProject(root);
        setup.save(
                project,
                new ProjectLocalStudioSetup(
                        System.getProperty("studio.test.runtimeInstall"), null));
        try (var workers = Executors.newSingleThreadExecutor();
                var packer = Packer.bootstrap(mapper, ignored -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), mapper);
            var build =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(layouts),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(
                                    InstalledNativePacker.create(packer.workspaceService(), mapper))
                            .withManifestExecution(InstalledNativePacker.manifest())
                            .withAssetPreflight(
                                    new AssetBudgetInspection(
                                            mapper, packer.workspaceService(), setup::load))
                            .withNativeSceneTarget(
                                    new AssetCapacityProfiles(mapper)::nativeSceneTarget)
                            .preparePlay(project, setup.load(project), ignored -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(60, TimeUnit.SECONDS);
            assertTrue(
                    build.success(),
                    () ->
                            build.issues().stream()
                                    .map(issue -> issue.toMap().toString())
                                    .toList()
                                    .toString());
            var session =
                    new HeadlessProcessGateway(mapper, setup::load)
                            .boot(project, "pong-lifecycle", build);
            try {
                check.run(session);
            } finally {
                session.shutdown().toCompletableFuture().get(10, TimeUnit.SECONDS);
            }
        }
    }

    private static BufferedImage awaitCourt(HeadlessGateway.Session session) throws Exception {
        for (int i = 0; i < 120; i++) {
            var frame = advance(session, 1);
            if (frame.getRGB(100, 70) == COURT) return frame;
        }
        throw new AssertionError("Pong scene did not become visible");
    }

    private static BufferedImage advance(HeadlessGateway.Session session, int count)
            throws Exception {
        var outcome = session.advance(count, ignored -> {});
        assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
        assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
        return ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
    }
}
