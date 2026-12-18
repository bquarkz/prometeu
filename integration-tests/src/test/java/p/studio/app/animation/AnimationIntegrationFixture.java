package p.studio.app.animation;

import static org.junit.jupiter.api.Assertions.*;
import static p.animation.AnimationDocument.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.animation.*;
import p.packer.Packer;
import p.packer.messages.*;
import p.studio.api.assets.animation.*;
import p.studio.api.automation.*;
import p.studio.api.project.ProjectReference;
import p.studio.app.assets.PackerGlyphBankLayouts;
import p.studio.app.mcp.*;
import p.studio.core.assets.PackerAssetCatalog;
import p.studio.core.assets.animation.*;
import p.studio.core.project.*;
import p.studio.core.session.*;

class AnimationIntegrationFixture {
    @TempDir Path root;
    final ObjectMapper mapper = new ObjectMapper();
    final UUID uuid = UUID.fromString("12345678-1234-1234-1234-123456789abc");
    Packer packer;
    PackerGlyphBankLayouts layouts;
    DefaultAnimationService engine;
    ManualAnimationService manual;
    ProjectReference project;
    Path bankRoot;

    @BeforeEach
    void setup() throws Exception {
        root = root.toRealPath();
        bankRoot = Files.createDirectories(root.resolve("assets/hero"));
        Files.createDirectories(root.resolve("assets/.prometeu"));
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"app\",\"version\":\"1.0.0\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        var manifest =
                mapper.createObjectNode()
                        .put("schema_version", 1)
                        .put("asset_uuid", uuid.toString())
                        .put("name", "hero")
                        .put("type", "glyph_bank");
        manifest.putObject("preload").put("enabled", false);
        var output =
                manifest.putObject("output").put("format", "GLYPH/indexed_v1").put("codec", "NONE");
        output.putObject("metadata").put("tile_size", "16x16").put("specialization", "sprite");
        output.putObject("pipeline")
                .putArray("palettes")
                .addObject()
                .put("index", 0)
                .putObject("palette")
                .putArray("rgba8888")
                .add(0xff0000ff)
                .add(0x00ff00ff)
                .add(0x0000ffff);
        var artifacts = manifest.putArray("artifacts");
        int[] colors = {0xffff0000, 0xff00ff00, 0xff0000ff};
        for (int i = 0; i < 3; i++) {
            var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) image.setRGB(x, y, colors[i]);
            var path = bankRoot.resolve("g" + i + ".png");
            ImageIO.write(image, "png", path.toFile());
            artifacts
                    .addObject()
                    .put("artifact_id", "g" + i)
                    .put("file", "g" + i + ".png")
                    .put("index", i)
                    .put("fingerprint", AnimationRevision.of(Files.readAllBytes(path)));
        }
        mapper.writeValue(bankRoot.resolve("asset.json").toFile(), manifest);
        var registry = mapper.createObjectNode().put("schema_version", 1).put("next_asset_id", 2);
        registry.putArray("assets")
                .addObject()
                .put("asset_id", 1)
                .put("asset_uuid", uuid.toString())
                .put("root", "hero")
                .put("included_in_build", true);
        mapper.writeValue(root.resolve("assets/.prometeu/index.json").toFile(), registry);
        packer = Packer.bootstrap(mapper, event -> {});
        layouts = new PackerGlyphBankLayouts(packer.workspaceService(), mapper);
        engine =
                new DefaultAnimationService(
                        layouts, new PackerAssetCatalog(packer.workspaceService()));
        manual = new ManualAnimationService(engine, path -> () -> {});
        project =
                new ProjectCatalogService(
                                root.getParent(), mapper, new ProjectLocalStudioSetupStore(mapper))
                        .openProject(root);
    }

    @AfterEach
    void close() {
        packer.close();
    }

    AnimationDocument document() {
        var bindings =
                layouts.resolve(root, uuid).glyphs().stream()
                        .map(g -> new Binding(g.artifactId(), g.authoredIndex(), g.fingerprint()))
                        .toList();
        return new AnimationDocument(
                1,
                uuid.toString(),
                bindings,
                List.of(
                        new Animator(
                                "hero",
                                "idle",
                                List.of(
                                        new Clip(
                                                "idle",
                                                "loop",
                                                List.of(
                                                        new Frame("g0", 2),
                                                        new Frame("g1", 3),
                                                        new Frame("g2", 1)))))));
    }

    AnimationService.Request request(
            AnimationService.Operation op,
            String revision,
            AnimationDocument doc,
            String hash,
            String bankRevision) {
        return new AnimationService.Request(
                op, project, uuid, "hero", "idle", 2L, 0, revision, doc, hash, bankRevision);
    }
}
