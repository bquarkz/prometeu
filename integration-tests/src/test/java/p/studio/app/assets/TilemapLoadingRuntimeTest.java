package p.studio.app.assets;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.studio.api.assets.AssetReference;
import p.studio.api.automation.AutomationOutcome;
import p.studio.api.automation.TaskTools;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.app.compiler.InstalledCompilerGateway;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.app.runtime.HeadlessProcessGateway;
import p.studio.core.assets.PackerAssetCommands;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.runtime.HeadlessGateway;
import p.studio.core.shipper.StudioShipperService;

@Tag("integration")
class TilemapLoadingRuntimeTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void arenaLoadsBoardIntoItsDeclaredSlotBeforeDisplayingIt() throws Exception {
        var baseline = play("preloaded", true);
        var loaded = play("on-demand", false);
        assertEquals(640, loaded.getWidth());
        assertEquals(360, loaded.getHeight());
        assertEquals(0xff38caaa, loaded.getRGB(23, 23));
        assertEquals(0xff8de3ff, loaded.getRGB(55, 23));
        assertArrayEquals(pixels(baseline), pixels(loaded));
    }

    private BufferedImage play(String fixture, boolean preloaded) throws Exception {
        var root = temp.resolve(fixture);
        PongAssetFixture.withGlyphs(root, preloaded);
        var setup =
                new ProjectLocalStudioSetup(System.getProperty("studio.test.runtimeInstall"), null);
        var project =
                new ProjectCatalogService(temp, json, new ProjectLocalStudioSetupStore(json))
                        .openProject(root);
        try (var workers = Executors.newSingleThreadExecutor();
                var packer = Packer.bootstrap(json, event -> {})) {
            var service = packer.workspaceService();
            var shipper =
                    new StudioShipperService(
                                    InstalledCompilerGateway.create(null),
                                    service,
                                    json,
                                    new ExecutorOperationExecutor(workers))
                            .withPackExecution(InstalledNativePacker.create(service, json))
                            .withManifestExecution(InstalledNativePacker.manifest())
                            .withAssetPreflight(
                                    new AssetBudgetInspection(json, service, ignored -> setup))
                            .withNativeSceneTarget(
                                    new AssetCapacityProfiles(json)::nativeSceneTarget);
            var build =
                    shipper.preparePlay(project, setup, ignored -> {})
                            .completion()
                            .toCompletableFuture()
                            .get(60, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            var output = build.manifestPath().getParent();
            var table = json.readTree(output.resolve("asset_table.json").toFile());
            int board = bankId(table, "TILEMAP");
            int signals = bankId(table, "GLYPH");
            var preload = json.readTree(output.resolve("preload.json").toFile());
            assertEquals(preloaded ? 2 : 0, preload.size());
            assertEquals(
                    preloaded,
                    StreamSupport.stream(preload.spliterator(), false)
                            .anyMatch(row ->
                                    row.path("asset_id").asInt() == signals
                                            && row.path("slot").asInt(-1) == 0));
            assertEquals(
                    preloaded,
                    StreamSupport.stream(preload.spliterator(), false)
                            .anyMatch(row -> row.path("asset_id").asInt() == board));
            var arena = json.readTree(root.resolve("scenes/Pong.json").toFile());
            assertEquals(preloaded ? 0 : 1, arena.at("/banks/0/slot").asInt(-1));

            var runtime =
                    new HeadlessProcessGateway(json, ignored -> setup)
                            .bootTest(project, fixture, build, Map.of());
            BufferedImage image;
            try {
                image = frame(runtime);
                if (!preloaded) {
                    assertNotEquals(0xff38caaa, image.getRGB(23, 23));
                    assertNotEquals(0xff8de3ff, image.getRGB(55, 23));
                }
                for (int i = 0;
                        i < 120
                                && (image.getRGB(23, 23) != 0xff38caaa
                                        || image.getRGB(193, 159) != 0xff4dedcd);
                        i++) image = frame(runtime);
                assertEquals(0xff38caaa, image.getRGB(23, 23), fixture);
                assertArrayEquals(pixels(image), pixels(frame(runtime)));
                if (!preloaded) {
                    var binds =
                            runtime.logs(null, 128).events().stream()
                                    .map(event -> event.event())
                                    .filter(event -> event.name().equals("glyph_lab.tilemap_bound"))
                                    .toList();
                    assertEquals(1, binds.size());
                    var fields = binds.getFirst().properties();
                    assertEquals(board, fields.get("assetId").wireValue());
                    assertEquals(1, fields.get("slot").wireValue());
                }
            } finally {
                runtime.shutdown().toCompletableFuture().get(10, TimeUnit.SECONDS);
            }
            if (!preloaded) {
                var before = cartridgeFiles(output);
                var commands = new PackerAssetCommands(service);
                assertTrue(
                        commands.updateBuildParticipation(
                                        project, AssetReference.forAssetId(signals), false)
                                .successful());
                var failed =
                        shipper.preparePlay(project, setup, ignored -> {})
                                .completion()
                                .toCompletableFuture()
                                .get(60, TimeUnit.SECONDS);
                assertFalse(failed.success());
                assertTrue(
                        failed.diagnostics().stream()
                                .anyMatch(d ->
                                        d.contains("Arena Pong → assets.board → assets.signals")),
                        failed.diagnostics().toString());
                var after = cartridgeFiles(output);
                assertEquals(before.keySet(), after.keySet());
                before.forEach((name, bytes) ->
                        assertArrayEquals(bytes, after.get(name), name.toString()));
            }
            return image;
        }
    }

    private Map<Path, byte[]> cartridgeFiles(Path directory) throws IOException {
        var result = new HashMap<Path, byte[]>();
        try (var files = Files.walk(directory)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                result.put(directory.relativize(file), Files.readAllBytes(file));
            }
        }
        return result;
    }

    private int bankId(JsonNode table, String type) {
        return StreamSupport.stream(table.spliterator(), false)
                .filter(row -> type.equals(row.path("bank_type").asText()))
                .findFirst()
                .orElseThrow()
                .get("asset_id")
                .intValue();
    }

    private BufferedImage frame(HeadlessGateway.Session runtime) throws Exception {
        var outcome = runtime.advance(1, ignored -> {});
        assertEquals(AutomationOutcome.Kind.SUCCEEDED, outcome.kind(), outcome.toString());
        assertNull(runtime.call(TaskTools.HeadlessAction.FAULT, Map.of()).values().get("fault"));
        return ImageIO.read(new ByteArrayInputStream(outcome.capture().png()));
    }

    private int[] pixels(BufferedImage image) {
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }
}
