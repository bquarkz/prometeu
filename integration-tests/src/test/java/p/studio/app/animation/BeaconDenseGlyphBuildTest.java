package p.studio.app.animation;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.packer.messages.PackWorkspaceRequest;
import p.packer.messages.PackerOperationStatus;
import p.packer.messages.PackerProjectContext;
import p.studio.app.BeaconWorkshopFixture;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.packer.InstalledNativePacker;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.workspaces.AssetSurfaceContextLoader;
import p.studio.test.InstalledBackendPipeline;
import p.studio.utilities.logs.LogAggregator;

@Tag("integration")
class BeaconDenseGlyphBuildTest {
    @TempDir Path root;

    @Test
    void survivingSpriteAliasFollowsDensePublicationAfterEarlierRemoval() throws Exception {
        var json = new ObjectMapper();
        BeaconWorkshopFixture.extract(root, json);
        var manifestPath = root.resolve("assets/workshop/asset.json");
        var animationPath = root.resolve("assets/workshop/animations.studio.json");
        var materialPath = root.resolve("assets/workshop/glyph-material.json");
        var source = Files.readString(root.resolve("src/game/glyphs.pbs"));
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;\n");
        Files.writeString(
                root.resolve("src/main.pbs"),
                "import { WorkshopDirectorDef } from @workshop:game;\n[Frame] fn frame() -> void {}\n");
        try (var packer = Packer.bootstrap(json, event -> {})) {
            var layouts = new PackerGlyphBankLayouts(packer.workspaceService(), json);
            build(packer, layouts, 25);
            var manifest = json.readTree(manifestPath.toFile());
            remove((ArrayNode) manifest.path("artifacts"), "artifact_id", "robot_s_step");
            assertEquals(
                    25, find(manifest.path("artifacts"), "exit_closed").path("index").intValue());
            json.writeValue(manifestPath.toFile(), manifest);
            var animation = json.readTree(animationPath.toFile());
            remove((ArrayNode) animation.path("bindings"), "artifact_id", "robot_s_step");
            for (var animator : animation.path("animators"))
                for (var clip : animator.path("clips"))
                    if ("move_s".equals(clip.path("name").asText()))
                        remove((ArrayNode) clip.path("frames"), "artifact_id", "robot_s_step");
            json.writeValue(animationPath.toFile(), animation);
            var material = json.readTree(materialPath.toFile());
            remove(
                    (ArrayNode) material.path("schemas").get(0).path("artifact_bindings"),
                    "artifact_id",
                    "robot_s_step");
            json.writeValue(materialPath.toFile(), material);
            build(packer, layouts, 24);
            assertEquals(source, Files.readString(root.resolve("src/game/glyphs.pbs")));
            assertEquals(
                    25,
                    find(json.readTree(manifestPath.toFile()).path("artifacts"), "exit_closed")
                            .path("index")
                            .intValue());
        }
    }

    private void build(Packer packer, PackerGlyphBankLayouts layouts, int expected)
            throws Exception {
        var context = new PackerProjectContext("beacon-workshop", root);
        var result =
                InstalledNativePacker.pack(
                        packer.workspaceService(), new PackWorkspaceRequest(context));
        assertEquals(PackerOperationStatus.SUCCESS, result.status(), result.toString());
        var table =
                new ObjectMapper()
                        .readTree(root.resolve("build/asset_table_metadata.json").toFile());
        var glyph = table.findValues("glyph_indices").getFirst();
        assertEquals(expected, glyph.path("exit_closed").intValue());
        var surface =
                new AssetSurfaceContextLoader(layouts)
                        .load(root, FrontendRegistryService.getDefaultProvider());
        var bank =
                surface.assets().stream()
                        .filter(a -> "assets.glyph.workshop".equals(a.address()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(expected, bank.integerMembers().get("tile:exit_closed"));
        assertEquals(expected + 2, glyph.path("equipment_rack").intValue());
        assertEquals(expected + 2, bank.integerMembers().get("tile:equipment_rack"));
        var image = ImageIO.read(root.resolve("assets/workshop/equipment_rack.png").toFile());
        assertEquals(64, image.getWidth());
        assertEquals(256, image.getHeight());
        var animation =
                surface.animations().stream()
                        .filter(a ->
                                a.definitionPath()
                                        .equals(
                                                root.resolve(
                                                        "assets/workshop/animations.studio.json")))
                        .findFirst()
                        .orElseThrow();
        var drone =
                animation.bank().published(animation.document()).bindings().stream()
                        .filter(binding -> "drone_0".equals(binding.artifactId()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(expected == 25 ? 16 : 15, drone.glyphId());
        var build =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, root.toString()));
        build.glyphBankLayoutSource = layouts;
        assertTrue(
                InstalledBackendPipeline.create()
                                .compile(build, LogAggregator.stdout())
                                .bytecodeBytes()
                                .length
                        > 0);
    }

    private static void remove(ArrayNode values, String field, String id) {
        for (int i = 0; i < values.size(); i++)
            if (id.equals(values.get(i).path(field).asText())) {
                values.remove(i);
                return;
            }
        fail("Missing " + id);
    }

    private static JsonNode find(JsonNode values, String id) {
        for (var value : values) if (id.equals(value.path("artifact_id").asText())) return value;
        throw new AssertionError("Missing " + id);
    }
}
