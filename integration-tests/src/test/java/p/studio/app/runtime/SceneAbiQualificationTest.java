package p.studio.app.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.execution.*;
import p.studio.api.project.*;
import p.studio.api.automation.TaskTools;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.core.project.*;
import p.studio.core.runtime.*;
import p.studio.core.shipper.StudioShipperService;
import p.studio.app.compiler.CompilerBuildGatewayAdapter;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.app.runtime.studio.StudioRuntimeGateway;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Qualifies a runtime candidate without a provisional Scene ABI marker. */
@org.junit.jupiter.api.Tag("integration")
class SceneAbiQualificationTest {
    @TempDir Path root;
    final ObjectMapper json = new ObjectMapper();
    @Test void qualifiesAuthoredNativeSceneOnSelectedRuntime() throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("prometeu.json"), """
                {"name":"board","version":"1","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"00000000-0000-4000-8000-00000000002a","identity_sha256":"0000000000000000000000000000000000000000000000000000000000000000","dependencies":[]}
                """);
        var board = ProjectSceneFiles.create(root, "Board");
        board.add(null, "object", "Object");
        board.attach("object", "SpriteRenderer");
        var bank = Files.createDirectories(root.resolve("assets/room"));
        try (var files = Files.list(Path.of(System.getProperty("studio.test.workshop"), "assets/workshop"))) {
            for (var file : files.toList()) Files.copy(file, bank.resolve(file.getFileName()));
        }
        var metadata = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(bank.resolve("asset.json").toFile());
        metadata.withObjectProperty("preload").put("enabled", false);
        json.writeValue(bank.resolve("asset.json").toFile(), metadata);
        var index = json.createObjectNode().put("schema_version", 1).put("next_asset_id", 2);
        index.putArray("assets").addObject().put("asset_id", 1).put("asset_uuid", metadata.path("asset_uuid").asText())
                .put("root", "room").put("included_in_build", true);
        Files.createDirectories(root.resolve("assets/.prometeu"));
        json.writeValue(root.resolve("assets/.prometeu/index.json").toFile(), index);
        var scenePath = root.resolve("scenes/Board.json");
        var scene = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(scenePath.toFile());
        var object = (com.fasterxml.jackson.databind.node.ObjectNode) scene.withArray("gameObjects").get(0);
        object.putObject("transform").put("x", 100).put("y", 100);
        var sprite = object.withObjectProperty("behaviourProperties").withObjectProperty("SpriteRenderer");
        sprite.putObject("tile").put("bank", metadata.path("asset_uuid").asText()).put("member", "equipment_rack");
        sprite.putObject("palette").put("bank", metadata.path("asset_uuid").asText()).put("member", "original:workshop");
        scene.putArray("banks").addObject().put("asset", "assets.room").put("slot", 0);
        json.writeValue(scenePath.toFile(), scene);
        ScenePlayCompositionFiles.save(root, new ScenePlayComposition(List.of(new ScenePlayComposition.Row("Board", true))));
        var store = new ProjectLocalStudioSetupStore(json);
        var project = new ProjectCatalogService(root.getParent(), json, store).openProject(root);
        var setup = new ProjectLocalStudioSetup(System.getProperty("studio.test.runtimeInstall"), null);
        store.save(project, setup);
        var profiles = new p.studio.app.assets.AssetCapacityProfiles(json);
        assertEquals(p.studio.api.assets.AssetBudgets.QualificationState.declared, profiles.select(setup).state(),
                "the selected installation must match the Studio product version");
        var captureDirectory = System.getenv("PROMETEU_SCENE_ABI_EVIDENCE");
        try (var workers = Executors.newSingleThreadExecutor(); var packer = p.packer.Packer.bootstrap(json, ignored -> {})) {
            var layouts = new p.studio.app.assets.PackerGlyphBankLayouts(packer.workspaceService(), json);
            var service = new StudioShipperService(new CompilerBuildGatewayAdapter(layouts, null), packer.workspaceService(),
                    json, new ExecutorOperationExecutor(workers)).withPackExecution(p.studio.app.packer.InstalledNativePacker.create(packer.workspaceService(), json)).withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest()).withAssetPreflight(
                    new p.studio.app.assets.AssetBudgetInspection(json, packer.workspaceService(), store::load));
            var build = service.preparePlay(project, setup, ignored -> {}).completion().toCompletableFuture().get(60, TimeUnit.SECONDS);
            assertTrue(build.success(), build.diagnostics().toString());
            var manifest = json.readTree(build.manifestPath().toFile());
            var capabilities = new HashSet<String>();
            manifest.path("capabilities").forEach(value -> capabilities.add(value.asText()));
            assertTrue(capabilities.containsAll(Set.of("scene", "composer")), capabilities.toString());
            var bytes = Files.readAllBytes(build.manifestPath().getParent().resolve("program.pbx"));
            var symbols = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
            for (var symbol : List.of("scene_arena", "loading_epoch", "renderer_create", "paint"))
                assertTrue(symbols.contains(symbol), "missing native scene binding " + symbol);
            try (var oracle = new DirectHeadlessOracle(Path.of(setup.prometeuRuntimePath()), build.manifestPath().getParent())) {
                var advanced = oracle.call("advance", json.createObjectNode().put("frames", 80));
                assertEquals("completed", advanced.path("stop").asText(), advanced.toString());
                assertTrue(oracle.call("get_fault").isNull());
                var capture = oracle.call("capture");
                var image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(
                        Base64.getDecoder().decode(capture.path("data").asText())));
                assertNotNull(image);
                boolean visible = false;
                for (int y = 100; y < 132; y++) for (int x = 100; x < 132; x++)
                    visible |= (image.getRGB(x, y) & 0x00ffffff) != 0;
                assertTrue(visible, "authored scene must paint the resident glyph");
            }
            var evidence = Files.createDirectories(captureDirectory == null ? root.resolve("qualification-evidence") : Path.of(captureDirectory));
            Files.write(evidence.resolve("program.pbx"), bytes);
            Files.copy(build.manifestPath(), evidence.resolve("manifest.json"), StandardCopyOption.REPLACE_EXISTING);
        }
    }

}
