package p.studio.app.animation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.studio.api.automation.AutomationOutcome;
import p.studio.api.automation.TaskTools;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.app.BeaconWorkshopFixture;
import p.studio.app.assets.AssetBudgetInspection;
import p.studio.app.assets.AssetCapacityProfiles;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.compiler.InstalledCompilerGateway;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.app.packer.NativePackExecution;
import p.studio.app.runtime.HeadlessProcessGateway;
import p.studio.app.runtime.UnqualifiedHeadlessTestSession;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.runtime.HeadlessGateway;
import p.studio.core.shipper.StudioShipperService;

/** The installed example is packed and run through the same Scene Play path as Studio. */
@Tag("integration")
class BeaconWorkshopInstalledRuntimeTest {
    @TempDir Path root;
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void sceneBootsMovesCameraAndRestartsWithRealInput() throws Exception {
        runScene(
                false,
                false,
                session -> {
                    BufferedImage initial = ready(session);
                    assertIndicators(initial, false, false, false);
                    assertEquals(
                            0xff39556a,
                            initial.getRGB(10, 92),
                            "Wall tile must render from the terrain bank");
                    assertEquals(
                            0xff182735,
                            initial.getRGB(42, 92),
                            "Floor tile must render from the terrain bank");
                    int[] start = robot(initial);
                    assertEquals(
                            64, start[0], "The GameObject's authored X must set the robot start");
                    var moved = advance(session, 20, Map.of("right", true));
                    var after = robot(moved);
                    assertNotNull(after, "Robot remains visible after moving");
                    assertTrue(
                            after[0] >= start[0] + 32,
                            "Input should move the Scene's robot to the right");
                    var scrolling = advance(session, 180, Map.of("right", true));
                    assertIndicators(scrolling, false, false, false);
                    assertNotNull(robot(scrolling), "Camera should keep the moving robot visible");
                    assertEquals(
                            304,
                            robot(scrolling)[0],
                            "The camera should center the robot after scrolling begins");
                    var restarted = advance(session, 1, Map.of("start", true));
                    assertNotNull(robot(restarted));
                    assertEquals(
                            start[0],
                            robot(restarted)[0],
                            "Start returns the robot to its authored position");
                });
    }

    @Test
    void unqualifiedRuntimeRendersTerrainAndActors() throws Exception {
        BeaconWorkshopFixture.extract(root, mapper);
        var setup = new ProjectLocalStudioSetupStore(mapper);
        var project = new ProjectCatalogService(root.getParent(), mapper, setup).openProject(root);
        var install = Path.of(System.getProperty("studio.test.runtimeInstall"));
        setup.save(project, new ProjectLocalStudioSetup(install.toString(), null));
        try (var workers = Executors.newSingleThreadExecutor();
                var packer = Packer.bootstrap(mapper, ignored -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), mapper);
            var build =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(layouts),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers))
                            .withAssetPreflight(
                                    new AssetBudgetInspection(
                                            mapper, packer.workspaceService(), setup::load))
                            .withPackExecution(
                                    new NativePackExecution(
                                            new RuntimeSettingsStore() {
                                                @Override
                                                public String load() {
                                                    return install.toString();
                                                }

                                                @Override
                                                public void save(String value) {}
                                            },
                                            mapper,
                                            packer.workspaceService()))
                            .withManifestExecution(InstalledNativePacker.manifest())
                            .withNativeSceneTarget(
                                    new AssetCapacityProfiles(mapper)::nativeSceneTarget)
                            .preparePlay(project, setup.load(project), ignored -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(90, TimeUnit.SECONDS);
            assertTrue(
                    build.success(),
                    () ->
                            build.issues().stream()
                                    .map(issue -> issue.toMap().toString())
                                    .toList()
                                    .toString());
            var png =
                    UnqualifiedHeadlessTestSession.captureAfter(
                            mapper, install, build.manifestPath().getParent(), root, 120);
            var image = ImageIO.read(new ByteArrayInputStream(png));
            assertEquals(
                    0xff39556a,
                    image.getRGB(10, 92),
                    "Wall tile must render from the terrain bank");
            assertEquals(
                    0xff182735,
                    image.getRGB(42, 92),
                    "Floor tile must render from the terrain bank");
            assertNotNull(robot(image), "The sprite bank must render the robot");
            assertIndicators(image, false, false, false);
        }
    }

    @Test
    void productionBuildPublishesNativeCartridgeAndRuns() throws Exception {
        BeaconWorkshopFixture.extract(root, mapper);
        var setupStore = new ProjectLocalStudioSetupStore(mapper);
        var project =
                new ProjectCatalogService(root.getParent(), mapper, setupStore).openProject(root);
        var install = Path.of(System.getProperty("studio.test.runtimeInstall"));
        var setup = new ProjectLocalStudioSetup(install.toString(), null);
        setupStore.save(project, setup);
        try (var workers = Executors.newSingleThreadExecutor();
                var packer = Packer.bootstrap(mapper, ignored -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), mapper);
            var shipper =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(layouts),
                                    packer.workspaceService(),
                                    mapper,
                                    new ExecutorOperationExecutor(workers))
                            .withAssetPreflight(
                                    new AssetBudgetInspection(
                                            mapper, packer.workspaceService(), setupStore::load))
                            .withPackExecution(
                                    InstalledNativePacker.create(packer.workspaceService(), mapper))
                            .withManifestExecution(InstalledNativePacker.manifest())
                            .withNativeSceneTarget(
                                    new AssetCapacityProfiles(mapper)::nativeSceneTarget);
            var build =
                    shipper.prepare(project, setup, ignored -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(90, TimeUnit.SECONDS);
            assertTrue(build.success(), () -> build.issues().toString());
            Path pgc =
                    shipper.publish(project, setup, 1, null)
                            .completion()
                            .toCompletableFuture()
                            .get(90, TimeUnit.SECONDS);
            assertTrue(Files.isRegularFile(pgc));
            var directoryFrame =
                    UnqualifiedHeadlessTestSession.captureAfter(
                            mapper, install, build.manifestPath().getParent(), root, 120);
            var packedFrame =
                    UnqualifiedHeadlessTestSession.captureAfter(mapper, install, pgc, root, 120);
            var directoryImage = ImageIO.read(new ByteArrayInputStream(directoryFrame));
            var packedImage = ImageIO.read(new ByteArrayInputStream(packedFrame));
            assertEquals(directoryImage.getWidth(), packedImage.getWidth());
            assertEquals(directoryImage.getHeight(), packedImage.getHeight());
            assertArrayEquals(
                    directoryImage.getRGB(
                            0,
                            0,
                            directoryImage.getWidth(),
                            directoryImage.getHeight(),
                            null,
                            0,
                            directoryImage.getWidth()),
                    packedImage.getRGB(
                            0,
                            0,
                            packedImage.getWidth(),
                            packedImage.getHeight(),
                            null,
                            0,
                            packedImage.getWidth()));
        }
    }

    @Test
    void equipmentRackRendersItsFullHeightAndClipsAtTheViewport() throws Exception {
        runRackScene(
                64,
                500,
                -1000,
                -64,
                session -> {
                    var image = ready(session);
                    assertEquals(0xff101c2a, image.getRGB(416, 48));
                    assertEquals(0xff39556a, image.getRGB(419, 51));
                    assertEquals(0xff101c2a, image.getRGB(416, 303));
                    assertEquals(0xff233549, image.getRGB(480, 200));
                });
        runScene(
                false,
                false,
                session -> {
                    var image = ready(session);
                    assertEquals(0xff101c2a, image.getRGB(416, 40));
                    assertEquals(0xff101c2a, image.getRGB(416, 167));
                    assertEquals(0xff233549, image.getRGB(416, 168));
                });
    }

    @Test
    void spriteRendererAppliesLivePriorityLayerAndPivotAtTheNextBlit() throws Exception {
        runScene(
                false,
                false,
                new int[] {64, 500, -1000, -64},
                root -> {
                    var source = root.resolve("src/game/main.pbs");
                    var text = Files.readString(source);
                    var needle = "declare struct WorkshopDirector with Behaviour pub mut (";
                    assertTrue(text.contains(needle));
                    Files.writeString(
                            source,
                            text.replace(
                                    needle,
                                    """
                                    implements Blitable for EquipmentRackActor using actor {
                                      fn blit() {
                                        if let value = actor.value { if let renderer = actor.renderer {
                                          if Pad.down(Button.A) { renderer.priority_write(0); }
                                          if Pad.down(Button.B) { renderer.priority_write(2); }
                                          if Pad.down(Button.X) { renderer.layer_write(0); }
                                          if Pad.down(Button.Y) { renderer.layer_write(1); renderer.pivot_write(new Vec2(16.0, 0.0)); }
                                          let effect = Composer.emit_screen_sprite(glyph_beacon_on(), 0,
                                              position_x(actor.owner) - value.camera.x(), position_y(actor.owner) - value.camera.y(),
                                              1, 0, false, false, 1);
                                        } }
                                      }
                                    }
                                    """
                                            + needle));
                },
                session -> {
                    var initial = ready(session);
                    var behind = advance(session, 2, Map.of("a", true));
                    var front = advance(session, 2, Map.of("b", true));
                    var lower = advance(session, 2, Map.of("x", true));
                    var pivot = advance(session, 2, Map.of("y", true));
                    int equalVsBehind = rackDifference(initial, behind);
                    int behindVsFront = rackDifference(behind, front);
                    int frontVsLower = rackDifference(front, lower);
                    int frontVsPivot = rackDifference(front, pivot);
                    assertEquals(
                            0,
                            equalVsBehind,
                            "the later immediate painter remains in front when priorities tie or the resident priority is lower");
                    assertTrue(behindVsFront > 0, "higher resident priority changes overlap");
                    assertTrue(
                            rackDifference(initial, front) > 0,
                            "higher resident priority draws the renderer over the later painter");
                    assertTrue(frontVsLower > 0, "lower layer changes overlap");
                    assertTrue(frontVsPivot > 0, "pivot moves the rack");
                    assertEquals(
                            initial.getRGB(416, 48),
                            pivot.getRGB(400, 48),
                            "pivot shifts the sprite origin left by 16 pixels");
                });
    }

    private static int rackDifference(BufferedImage first, BufferedImage second) {
        int changed = 0;
        for (int y = 48; y < 304; y++)
            for (int x = 400; x < 480; x++)
                if (first.getRGB(x, y) != second.getRGB(x, y)) changed++;
        return changed;
    }

    @Test
    void rackProjectionTracksCameraWithoutMovingTheAuthoredGameObject() throws Exception {
        runScene(
                false,
                false,
                null,
                root -> {
                    var source = root.resolve("src/game/main.pbs");
                    var text = Files.readString(source);
                    var marker = "declare struct WorkshopDirector with Behaviour pub mut (";
                    assertTrue(text.contains(marker));
                    Files.writeString(
                            source,
                            text.replace(
                                    marker,
                                    """
                                    implements Blitable for EquipmentRackActor using actor {
                                      fn blit() {
                                        // This independent marker exists only while the physical rack remains at its authored position.
                                        if position_x(actor.owner) == 416 && position_y(actor.owner) == 320 {
                                          let status = Composer.emit_screen_sprite(glyph_beacon_on(), 0, 8, 80, 3, 0, false, false, 255);
                                        }
                                      }
                                    }
                                    """
                                            + marker));
                    // Reverse the rack's behaviours: the projection must not depend on their blit
                    // order.
                    var path = root.resolve("scenes/Beacon Workshop.json");
                    var scene = (ObjectNode) mapper.readTree(path.toFile());
                    for (var object : scene.withArray("gameObjects"))
                        if (object.path("id").asText().equals("equipment_rack")) {
                            var behaviours = ((ObjectNode) object).putArray("behaviours");
                            behaviours.add("SpriteRenderer").add("EquipmentRackActor");
                        }
                    mapper.writeValue(path.toFile(), scene);
                },
                session -> {
                    var initial = ready(session);
                    assertTrue(hasMarker(initial), "Rack world position stays at (416,320)");
                    assertEquals(
                            0xff101c2a,
                            initial.getRGB(416, 40),
                            "Rack initially projects at its camera-adjusted position");
                    var moving = advance(session, 180, Map.of("right", true));
                    assertNotNull(robot(moving));
                    assertEquals(304, robot(moving)[0], "Camera follows the moving robot");
                    assertTrue(
                            hasMarker(moving),
                            "Camera movement must not overwrite the rack transform");
                    assertEquals(
                            0xff101c2a,
                            moving.getRGB(296, 40),
                            "Rack projection follows the moving camera");
                    assertEquals(
                            0xff101c2a,
                            moving.getRGB(297, 40),
                            "Rack border occupies this pixel before the next move");
                    var next = advance(session, 1, Map.of("right", true));
                    assertTrue(
                            hasMarker(next),
                            "The authored rack position remains unchanged on the next frame");
                    assertEquals(
                            0xff39556a,
                            next.getRGB(297, 40),
                            "Rack projection moves with the camera on the next frame");
                    var restarted = advance(session, 1, Map.of("start", true));
                    assertTrue(hasMarker(restarted), "Restart leaves the physical rack in place");
                    assertEquals(
                            0xff101c2a,
                            restarted.getRGB(416, 40),
                            "Rack projection follows the reset camera immediately");
                });
    }

    private static boolean hasMarker(BufferedImage image) {
        for (int y = 80; y < 112; y++)
            for (int x = 8; x < 40; x++) if (image.getRGB(x, y) == 0xff269281) return true;
        return false;
    }

    @Test
    void equipmentRackBlocksEachFace() throws Exception {
        runRackScene(
                392,
                400,
                -1000,
                -100,
                session -> {
                    int x = robot(ready(session))[0];
                    assertEquals(x, robot(advance(session, 12, Map.of("right", true)))[0]);
                    advance(session, 52, Map.of("up", true));
                    assertTrue(
                            robot(advance(session, 40, Map.of("right", true)))[0] >= x + 64,
                            "The robot can travel around the top of the rack");
                });
        runRackScene(
                472,
                400,
                -1000,
                -100,
                session -> {
                    int x = robot(ready(session))[0];
                    assertEquals(x, robot(advance(session, 12, Map.of("left", true)))[0]);
                });
        runRackScene(
                432,
                296,
                -1000,
                -1000,
                session -> {
                    int y = robot(ready(session))[1];
                    assertEquals(y, robot(advance(session, 12, Map.of("down", true)))[1]);
                });
        runRackScene(
                432,
                568,
                -1000,
                1000,
                session -> {
                    int y = robot(ready(session))[1];
                    assertEquals(y, robot(advance(session, 12, Map.of("up", true)))[1]);
                });
    }

    @Test
    void authoredPositionsSupportPulseVictoryAndRestart() throws Exception {
        runScene(
                true,
                false,
                session -> {
                    var image = ready(session);
                    assertIndicators(image, false, false, false);
                    assertEquals(80, robot(image)[0], "Edited robot position must be used");
                    assertEquals(
                            292, robot(image)[1], "Edited camera offset must change the framing");
                    image = advance(session, 1, Map.of("right", true, "a", true));
                    assertIndicators(image, true, false, false);
                    advance(session, 16, Map.of("right", true));
                    image = advance(session, 1, Map.of("right", true, "a", true));
                    assertIndicators(image, true, true, false);
                    advance(session, 16, Map.of("right", true));
                    image = advance(session, 1, Map.of("right", true, "a", true));
                    assertIndicators(image, true, true, true);
                    image = advance(session, 30, Map.of("right", true));
                    assertTrue(
                            victory(image),
                            "Three pulses and reaching the authored exit should win");
                    assertIndicators(image, true, true, true);
                    image = advance(session, 1, Map.of("start", true));
                    assertFalse(victory(image));
                    assertIndicators(image, false, false, false);
                    assertEquals(80, robot(image)[0]);
                });
    }

    @Test
    void droneContactReturnsRobotToTheAuthoredStart() throws Exception {
        runScene(
                true,
                true,
                session -> {
                    var initial = ready(session);
                    assertEquals(80, robot(initial)[0]);
                    var contact = advance(session, 1, Map.of("right", true));
                    assertEquals(
                            80,
                            robot(contact)[0],
                            "Drone contact returns the robot to its authored start");
                });
    }

    @FunctionalInterface
    private interface Scenario {
        void run(HeadlessGateway.Session session) throws Exception;
    }

    @FunctionalInterface
    private interface ProjectEdit {
        void edit(Path root) throws Exception;
    }

    private void runScene(boolean closeObjectives, boolean contact, Scenario scenario)
            throws Exception {
        runScene(closeObjectives, contact, null, scenario);
    }

    private void runRackScene(int x, int y, int cameraX, int cameraY, Scenario scenario)
            throws Exception {
        runScene(false, false, new int[] {x, y, cameraX, cameraY}, scenario);
    }

    private void runScene(
            boolean closeObjectives, boolean contact, int[] rackProbe, Scenario scenario)
            throws Exception {
        runScene(closeObjectives, contact, rackProbe, root -> {}, scenario);
    }

    private void runScene(
            boolean closeObjectives,
            boolean contact,
            int[] rackProbe,
            ProjectEdit edit,
            Scenario scenario)
            throws Exception {
        BeaconWorkshopFixture.extract(root, mapper);
        edit.edit(root);
        if (rackProbe != null) {
            var path = root.resolve("scenes/Beacon Workshop.json");
            var scene = (ObjectNode) mapper.readTree(path.toFile());
            for (var object : scene.withArray("gameObjects")) {
                var id = object.path("id").asText();
                if (id.equals("robot") || id.equals("camera")) {
                    int offset = id.equals("robot") ? 0 : 2;
                    ((ObjectNode) object)
                            .withObjectProperty("transform")
                            .put("x", rackProbe[offset])
                            .put("y", rackProbe[offset + 1]);
                }
            }
            mapper.writeValue(path.toFile(), scene);
        }
        if (closeObjectives) {
            var path = root.resolve("scenes/Beacon Workshop.json");
            var scene = (ObjectNode) mapper.readTree(path.toFile());
            for (var object : scene.withArray("gameObjects")) {
                int x =
                        switch (object.path("id").asText()) {
                            case "robot" -> 80;
                            case "beacon1" -> 112;
                            case "beacon2" -> 144;
                            case "beacon3" -> 176;
                            case "exit" -> 208;
                            default -> -1;
                        };
                if (x >= 0)
                    ((ObjectNode) object).withObjectProperty("transform").put("x", x).put("y", 672);
                if (object.path("id").asText().equals("camera"))
                    ((ObjectNode) object)
                            .withObjectProperty("transform")
                            .put("x", 0)
                            .put("y", -128);
                if (contact && object.path("id").asText().equals("drone1"))
                    ((ObjectNode) object)
                            .withObjectProperty("transform")
                            .put("x", 96)
                            .put("y", 672);
            }
            mapper.writeValue(path.toFile(), scene);
        }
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
                            .get(90, TimeUnit.SECONDS);
            assertTrue(
                    build.success(),
                    () ->
                            build.issues().stream()
                                    .map(issue -> issue.toMap().toString())
                                    .toList()
                                    .toString());
            var session =
                    new HeadlessProcessGateway(mapper, setup::load)
                            .boot(project, "beacon-workshop", build);
            try {
                scenario.run(session);
            } finally {
                session.shutdown().toCompletableFuture().get(10, TimeUnit.SECONDS);
            }
        }
    }

    private BufferedImage ready(HeadlessGateway.Session session) throws Exception {
        for (int i = 0; i < 120; i++) {
            var image = advance(session, 1, Map.of());
            if (robot(image) != null) return image;
        }
        throw new AssertionError("Scene should load and emit the robot");
    }

    private static boolean victory(BufferedImage image) {
        for (int y = 156; y < 168; y++)
            for (int x = 176; x < 464; x++) if (image.getRGB(x, y) == 0xff4de3b5) return true;
        return false;
    }

    private static void assertIndicators(
            BufferedImage image, boolean first, boolean second, boolean third) {
        boolean[] states = {first, second, third};
        for (int i = 0; i < states.length; i++) {
            int expected = states[i] ? 0xff4de3b5 : 0xff233549;
            assertEquals(
                    expected, image.getRGB(488 + i * 48 + 11, 48), "Beacon indicator " + (i + 1));
        }
    }

    private BufferedImage advance(
            HeadlessGateway.Session session, int ticks, Map<String, Object> input)
            throws Exception {
        session.call(TaskTools.HeadlessAction.CLEAR_INPUT, Map.of());
        if (!input.isEmpty()) session.call(TaskTools.HeadlessAction.SET_INPUT, input);
        var result = session.advance(ticks, ignored -> {});
        assertEquals(AutomationOutcome.Kind.SUCCEEDED, result.kind(), result.toString());
        assertNull(session.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
        return ImageIO.read(new ByteArrayInputStream(result.capture().png()));
    }

    private static int[] robot(BufferedImage image) {
        for (int y = 0; y < image.getHeight() - 24; y++)
            for (int x = 0; x < image.getWidth() - 24; x++) {
                if (image.getRGB(x + 15, y + 1) == 0xfff9ead3
                        && image.getRGB(x + 10, y + 5) == 0xffc9edf0
                        && image.getRGB(x + 8, y + 12) == 0xffc9edf0
                        && image.getRGB(x + 14, y + 19) == 0xffffbf69) return new int[] {x, y};
            }
        return null;
    }
}
