package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import p.studio.api.assets.*;
import p.studio.api.assets.metadata.*;
import p.studio.api.project.*;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.assets.*;
import p.studio.core.assets.metadata.AssetStudioMetadataService;
import p.studio.core.assets.scene.SceneBankWorkflowService;
import p.studio.core.project.*;
import p.studio.core.shipper.StudioShipperService;

/** Uses public asset commands on a disposable project; no private binary pack emitter. */
public final class SmallAssetProject implements AutoCloseable {
    public final ObjectMapper json = new ObjectMapper();
    public final Path root;
    public final p.packer.Packer packer;
    public final ProjectReference project;
    public final PackerAssetCommands commands;
    public final PackerAssetCatalog catalog;

    public SmallAssetProject(Path root) throws Exception {
        this.root = Files.createDirectories(root).toRealPath();
        root = this.root;
        Files.createDirectories(root.resolve("src"));
        Files.writeString(
                root.resolve("prometeu.json"),
                "{\"name\":\"capacityfixture\",\"version\":\"1.0.0\",\"language\":\"pbs\",\"stdlib\":\"1\",\"target\":\"Game\",\"manifest_version\":2,\"app_id\":\"12345678-1234-4234-8234-1234deadbeef\",\"identity_sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\",\"dependencies\":[]}");
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(root.resolve("src/main.pbs"), "[Frame] fn frame() -> void {}\n");
        packer = p.packer.Packer.bootstrap(json, event -> {});
        commands = new PackerAssetCommands(packer.workspaceService());
        catalog = new PackerAssetCatalog(packer.workspaceService());
        project =
                new ProjectCatalogService(
                                root.getParent(), json, new ProjectLocalStudioSetupStore(json))
                        .openProject(root);
    }

    public AssetReference glyph(String name, boolean preload) throws Exception {
        return glyph(name, preload, "tilemap");
    }

    public AssetReference glyph(String name, boolean preload, String specialization)
            throws Exception {
        var created =
                commands.create(
                        project,
                        name,
                        name,
                        AssetFamily.GLYPH_BANK,
                        "GLYPH_INDEXED_V1",
                        "NONE",
                        preload);
        if (!created.successful()) throw new IllegalStateException(created.summary());
        var metadata = new java.util.LinkedHashMap<String, String>();
        metadata.put("tile_size", "16x16");
        if (specialization != null) metadata.put("specialization", specialization);
        var configured =
                commands.updateContract(
                        project, created.assetReference(), preload, "NONE", Map.of(), metadata);
        if (!configured.success()) throw new IllegalStateException(configured.errorMessage());
        var image =
                new java.awt.image.BufferedImage(
                        16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) image.setRGB(x, y, 0xffff0000);
        javax.imageio.ImageIO.write(image, "png", created.assetRoot().resolve("red.png").toFile());
        var palette =
                commands.applyPaletteOverhauling(
                        project,
                        created.assetReference(),
                        List.of(
                                Map.of(
                                        "palette_id",
                                        "original:base",
                                        "rgba8888",
                                        List.of(0xff0000ff))));
        if (!palette.success()) throw new IllegalStateException(palette.errorMessage());
        var composition =
                commands.applyBankComposition(
                        project, created.assetReference(), List.of("red.png"));
        if (!composition.success()) throw new IllegalStateException(composition.errorMessage());
        var artifact =
                json.readTree(created.assetRoot().resolve("asset.json").toFile())
                        .path("artifacts")
                        .get(0);
        var hash =
                p.animation.AnimationRevision.of(
                        Files.readAllBytes(created.assetRoot().resolve("red.png")));
        var binding =
                new AssetStudioGlyphMaterialArtifactBinding(
                        artifact.path("artifact_id").asText(), hash);
        var group =
                new AssetStudioGlyphMaterialSchema(
                        "base",
                        AssetStudioGlyphMaterialSchemaStatus.OK,
                        1,
                        Map.of(0, "#FF0000FF"),
                        List.of(binding));
        var material =
                new AssetStudioGlyphMaterialMetadata(
                        List.of(group),
                        List.of(),
                        created.assetRoot().resolve("glyph-material.json"));
        var result =
                new AssetStudioMetadataService(json)
                        .writeGlyphMaterialMetadata(created.assetRoot(), material);
        if (!result.successful()) throw new IllegalStateException(result.message());
        return created.assetReference();
    }

    public void sound(String name) throws Exception {
        var created =
                commands.create(
                        project, name, name, AssetFamily.SOUND_BANK, "SOUND_V1", "NONE", true);
        if (!created.successful()) throw new IllegalStateException(created.summary());
        var bank = created.assetRoot();
        try (var sample =
                SmallAssetProject.class.getResourceAsStream(
                        "/fixtures/sound-input/sources/22-kick.wav")) {
            Files.copy(Objects.requireNonNull(sample), bank.resolve("kick.wav"));
        }
        Files.writeString(
                bank.resolve("bank.json"),
                """
                {"name":"drums","samples":[{"file":"kick.wav","public_name":"kick"}]}
                """);
        var result =
                commands.applyBankComposition(
                        project, created.assetReference(), List.of("bank.json"));
        if (!result.success()) throw new IllegalStateException(result.errorMessage());
    }

    public AssetReference scene(String name, AssetReference glyph, boolean preload)
            throws Exception {
        var created =
                commands.create(
                        project,
                        name,
                        name,
                        AssetFamily.SCENE_BANK,
                        "SCENE_TILED_V1",
                        "NONE",
                        preload);
        if (!created.successful()) throw new IllegalStateException(created.summary());
        var source =
                catalog.list(project, false).stream()
                        .filter(a -> a.reference().equals(glyph))
                        .findFirst()
                        .orElseThrow();
        var layers = new ArrayList<AssetStudioSceneLayerBinding>();
        for (int i = 1; i <= 4; i++)
            layers.add(
                    new AssetStudioSceneLayerBinding(
                            false,
                            i,
                            "Layer " + i,
                            1,
                            1,
                            "scene.tmx",
                            root.resolve("assets").relativize(source.root()).toString(),
                            1,
                            1,
                            0,
                            List.of(AssetStudioSceneTile.inactive(0))));
        var metadata =
                new AssetStudioSceneBankMetadata(
                        1, 1, 4, layers, created.assetRoot().resolve("scene-bank.studio.json"));
        var write =
                new AssetStudioMetadataService(json)
                        .writeSceneBankMetadata(created.assetRoot(), metadata);
        if (!write.successful()) throw new IllegalStateException(write.message());
        new SceneBankWorkflowService(catalog, json)
                .writeComposition(project, created.assetRoot(), metadata);
        return created.assetReference();
    }

    public p.studio.api.shipper.ShipperPrepareResult build() throws Exception {
        try (var workers = Executors.newSingleThreadExecutor()) {
            return new StudioShipperService(
                            p.studio.app.compiler.InstalledCompilerGateway.create(null),
                            packer.workspaceService(),
                            json,
                            new ExecutorOperationExecutor(workers))
                    .withPackExecution(
                            p.studio.app.packer.InstalledNativePacker.create(
                                    packer.workspaceService(), json))
                    .withManifestExecution(p.studio.app.packer.InstalledNativePacker.manifest())
                    .prepare(project, event -> {})
                    .completion()
                    .toCompletableFuture()
                    .get(45, TimeUnit.SECONDS);
        }
    }

    @Override
    public void close() {
        packer.close();
    }
}
