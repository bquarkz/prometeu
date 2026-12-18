package p.studio.app.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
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
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.app.GameProjectFixture;
import p.studio.app.assets.AssetBudgetInspection;
import p.studio.app.assets.AssetCapacityProfiles;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.compiler.CompilerBuildGatewayAdapter;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.runtime.HeadlessGateway;
import p.studio.core.shipper.StudioShipperService;

@Tag("integration")
class PongSceneInstalledRuntimeTest {
    @TempDir Path root;

    @Test
    void scenePositionsAndUiDriveThePlayableMatch() throws Exception {
        runScene(false, false, false);
    }

    @Test
    void controllersCanBeSwappedBetweenPrefabInstances() throws Exception {
        runScene(true, false, false);
    }

    @Test
    void scoreboardReflectsTheMatchScore() throws Exception {
        runScene(false, true, false);
    }

    @Test
    void removingBackgroundBehaviourRemovesItsRendering() throws Exception {
        runScene(false, false, true);
    }

    private void runScene(boolean swapped, boolean scoring, boolean removeBackground)
            throws Exception {
        var mapper = new ObjectMapper();
        var example = Path.of(System.getProperty("studio.test.pong"));
        GameProjectFixture.copy(example, root);
        var scenePath = root.resolve("scenes/Pong.json");
        var scene = mapper.readTree(scenePath.toFile());
        for (var object : scene.path("gameObjects")) {
            var id = object.path("id").asText();
            if (id.equals("background")) {
                var background = (ObjectNode) object;
                if (removeBackground) {
                    background.remove("behaviours");
                } else {
                    background
                            .putObject("behaviourProperties")
                            .putObject("ArenaBackground")
                            .put("red", 24)
                            .put("green", 50)
                            .put("blue", 74);
                }
            }
            if (id.equals("player")) {
                ((ObjectNode) object.path("transform")).put("x", 64);
            }
            if (scoring && id.equals("cpu")) {
                ((ObjectNode) object).remove("addedBehaviours");
            }
            if (swapped && (id.equals("player") || id.equals("cpu"))) {
                var attachment = (ObjectNode) object.path("addedBehaviours").path("paddle");
                var behaviours = attachment.putArray("behaviours");
                var properties = attachment.putObject("behaviourProperties");
                if (id.equals("player")) {
                    behaviours.add("CPUController");
                    properties
                            .putObject("CPUController")
                            .put("paddle", id)
                            .put("director", "director")
                            .put("ball", "ball");
                } else {
                    behaviours.add("PlayerController");
                    properties
                            .putObject("PlayerController")
                            .put("paddle", id)
                            .put("director", "director");
                }
            }
        }
        for (var component : scene.path("ui")) {
            if (component.path("id").asText().equals("match_overlay")) {
                ((ObjectNode) component).put("x", 160).put("y", 120);
            }
        }
        mapper.writeValue(scenePath.toFile(), scene);

        var setup = new ProjectLocalStudioSetupStore(mapper);
        var project = new ProjectCatalogService(root.getParent(), mapper, setup).openProject(root);
        setup.save(
                project,
                new ProjectLocalStudioSetup(
                        System.getProperty("studio.test.runtimeInstall"), null));
        try (var workers = Executors.newSingleThreadExecutor();
                var packer = Packer.bootstrap(mapper, ignored -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), mapper);
            var shipper =
                    new StudioShipperService(
                                    new CompilerBuildGatewayAdapter(layouts),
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
                                    new AssetCapacityProfiles(mapper)::nativeSceneTarget);
            var preparation =
                    scoring
                            ? shipper.prepare(project, setup.load(project), ignored -> {})
                            : shipper.preparePlay(project, setup.load(project), ignored -> {});
            var build = preparation.completion().toCompletableFuture().get(90, TimeUnit.SECONDS);
            assertTrue(
                    build.success(),
                    () ->
                            build.issues().stream()
                                    .map(issue -> issue.toMap().toString())
                                    .toList()
                                    .toString());
            var session =
                    new HeadlessProcessGateway(mapper, setup::load)
                            .boot(project, "pong-scene", build);
            try {
                BufferedImage menu = null;
                for (int i = 0; i < 120; i++) {
                    menu = advance(session, 1, Map.of());
                    if (menu.getRGB(161, 130) == 0xff4dedcd) break;
                }
                assertNotNull(menu);
                if (removeBackground) {
                    assertEquals(
                            0,
                            menu.getRGB(0, 0) & 0x00ffffff,
                            "The fresh cartridge leaves the margin blank");
                    assertNotEquals(
                            0xff0d1728,
                            menu.getRGB(30, 80),
                            "Removing ArenaBackground also removes the court");
                } else {
                    assertEquals(
                            0xff18324a,
                            menu.getRGB(0, 0),
                            "The background uses the behaviour's RGB fields");
                    assertEquals(0xff0d1728, menu.getRGB(30, 80));
                }
                assertEquals(
                        0xff4dedcd,
                        menu.getRGB(161, 130),
                        "The menu follows its authored UI position");
                assertEquals(
                        0xff4dedcd,
                        menu.getRGB(64, 182),
                        "The paddle follows its authored GameObject position");
                assertNotEquals(0xff4dedcd, menu.getRGB(42, 182));

                var serve = advance(session, 1, Map.of("start", true));
                assertEquals(
                        0xffffffff, serve.getRGB(317, 197), "Starting a match reveals the ball");
                if (scoring) {
                    assertEquals(
                            0xff4dedcd, serve.getRGB(274, 20), "The left score starts at zero");
                    advance(session, 1, Map.of("a", true));
                    var point = advance(session, 75, Map.of());
                    assertNotEquals(
                            0xff4dedcd,
                            point.getRGB(274, 20),
                            "A point removes the top segment of zero");
                    assertEquals(0xff4dedcd, point.getRGB(285, 23), "The left score shows one");
                    return;
                }
                var moved = advance(session, 3, Map.of("up", true));
                if (swapped) {
                    assertEquals(
                            0xffff8477,
                            moved.getRGB(590, 164),
                            "The player controller moves the right prefab");
                    assertEquals(
                            0xff4dedcd,
                            moved.getRGB(64, 182),
                            "The left prefab follows the CPU controller");
                    advance(session, 1, Map.of("a", true));
                    advance(session, 20, Map.of("down", true));
                    var rally = advance(session, 80, Map.of());
                    var leftPaddleTop = paddleTop(rally, 64, 0xff4dedcd);
                    assertTrue(leftPaddleTop >= 72, "The CPU paddle remains visible");
                    assertNotEquals(
                            182, leftPaddleTop, "The CPU on the left tracks an incoming ball");
                    return;
                }
                assertEquals(
                        0xff4dedcd,
                        moved.getRGB(64, 164),
                        "The attached player controller moves the paddle");
                advance(session, 1, Map.of("a", true));
                var paused = advance(session, 1, Map.of("start", true, "up", true));
                assertEquals(
                        0xff4dedcd, paused.getRGB(161, 130), "Pause displays the moved overlay");
                int paddleY = 164;
                assertEquals(0xff4dedcd, paused.getRGB(64, paddleY));
                var held = advance(session, 5, Map.of("up", true));
                assertEquals(
                        0xff4dedcd,
                        held.getRGB(64, paddleY),
                        "The paddle stays still while paused");
                advance(session, 1, Map.of("a", true));
                var resumed = advance(session, 1, Map.of("up", true));
                assertEquals(
                        0xff4dedcd,
                        resumed.getRGB(64, paddleY - 6),
                        "Input moves the paddle after resume");
            } finally {
                session.shutdown().toCompletableFuture().get(10, TimeUnit.SECONDS);
            }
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

    private int paddleTop(BufferedImage image, int x, int color) {
        for (int y = 72; y < 328; y++) {
            if (image.getRGB(x, y) == color) return y;
        }
        return -1;
    }
}
