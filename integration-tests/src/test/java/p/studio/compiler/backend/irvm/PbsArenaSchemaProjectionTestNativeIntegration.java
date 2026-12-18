package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.messages.FESurfaceContext.AssetTarget;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.ProjectOrganization;
import p.studio.compiler.models.ProjectOrganization.SourceRole;
import p.studio.compiler.models.SourceHandle;
import p.studio.test.RustBackendPipeline;
import p.studio.utilities.logs.LogAggregator;

class PbsArenaSchemaProjectionTestNativeIntegration {
    @Test
    void generatedBindingsCompileMultipleBehaviourReferences(@TempDir Path root)
            throws IOException {
        Files.writeString(root.resolve("prometeu.json"), MANIFEST.formatted(PBS));
        var module = Files.createDirectories(root.resolve("src/game"));
        Files.writeString(
                module.resolve("mod.barrel"),
                "pub struct Reader; pub rom ReaderDef; pub struct Peer; pub rom PeerDef;");
        Files.writeString(
                module.resolve("main.pbs"),
                """
                import { Behaviour } from @core:scene/arena;
                import { GameObject } from @core:scene/arena;
                import { SceneDef } from @core:scene;
                import { GameObjectDef } from @core:scene/arena;
                [Behaviour(name="Reader")]
                rom ReaderDef { [BehaviourRef(target="Peer")] first: int; [BehaviourRef(target="Peer")] second: int; }
                [Behaviour(name="Peer")] rom PeerDef {}
                declare struct Reader with Behaviour(pub mut first: optional Peer, pub mut second: optional Peer) {
                    ctor attach(owner: GameObject, config: ReaderDef) { this.first = none; this.second = none; }
                }
                declare struct Peer with Behaviour() { ctor attach(owner: GameObject, config: PeerDef) {} }
                """);
        Files.writeString(
                Files.createDirectories(root.resolve("scenes")).resolve("Lab.json"),
                """
                {"gameObjects":[{"id":"reader","name":"Reader","behaviours":["Reader"],
                "behaviourProperties":{"Reader":{"first":"one","second":"two"}}},
                {"id":"one","name":"One","behaviours":["Peer"]},
                {"id":"two","name":"Two","behaviours":["Peer"]}]}
                """);
        var context = compile(root, true);
        assertTrue(
                context.assetSurface.assets().stream()
                        .anyMatch(asset -> "SceneDef".equals(asset.romModel())));
    }

    private static final String MANIFEST =
            """
            {"name":"lab","version":"1.0.0",%s"stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
            """;
    private static final String PBS = "\"language\":\"pbs\",";
    private static final String PREFAB =
            """
            {"name":"Rig","gameObjects":[{"id":"source-root","name":"Rig","behaviours":["Reader"],
              "behaviourProperties":{"Reader":{"ticks":37,"peerObject":"source-peer"}},
              "children":[{"id":"source-peer","name":"Peer","behaviours":["Peer"]}]}]}
            """;

    @Test
    void fallbackPreservesPrefabFieldsReferencesAndRomBytes(@TempDir Path root) throws IOException {
        writeProject(root);
        for (boolean play : List.of(false, true)) {
            var control = compileVariant(root, PBS, play);
            for (var language : List.of("", "\"language\":\"\",", "\"language\":\"   \",")) {
                assertEquals(
                        control,
                        compileVariant(root, language, play),
                        "ROM IDs and bytes for " + language);
            }
        }
    }

    @Test
    void bootstrapOutsideDeclaredRootsKeepsPublicAndCompiledModuleIdentity(@TempDir Path root)
            throws IOException {
        writeProject(root);
        Files.writeString(root.resolve("prometeu.json"), MANIFEST.formatted(PBS));
        final var context = compile(root, true);
        final var bootstrapPaths =
                List.of(
                        Path.of("@generated/play/bootstrap.pbs"),
                        Path.of("@generated/play/mod.barrel"));
        final var handles = new ArrayList<SourceHandle>();
        for (final var source : context.fileTable.values()) {
            if (bootstrapPaths.contains(source.getRelativePath())) {
                handles.add(source);
            }
        }
        assertEquals(bootstrapPaths, handles.stream().map(SourceHandle::getRelativePath).toList());
        final var bootstrap = handles.getFirst().observation(4096).orElseThrow();
        final var barrel = handles.getLast().observation(4096).orElseThrow();
        assertArrayEquals(
                "import { ScenePlayDef } from @core:scene;\n".getBytes(StandardCharsets.UTF_8),
                bootstrap.bytes());
        assertArrayEquals(new byte[0], barrel.bytes());
        assertFalse(bootstrap.mixedRevisions());
        assertFalse(barrel.mixedRevisions());

        final var workspace = context.resolvedWorkspace;
        final var inventory =
                ProjectOrganization.fromAdmittedSources(workspace.mainProject(), handles);
        assertTrue(
                inventory.sources().stream().allMatch(source -> source.rootBindings().isEmpty()));
        final var organization =
                workspace
                        .frontendSpec()
                        .getProjectPolicy()
                        .orElseThrow()
                        .describe(inventory, () -> {});
        final var module = organization.associations().getFirst().group();
        assertEquals(List.of("@generated", "play"), module.segments());
        assertTrue(
                organization.associations().stream().allMatch(link -> link.group().equals(module)));
        assertEquals(
                1,
                organization.associations().stream()
                        .filter(link -> link.role() == SourceRole.MODULE_SURFACE)
                        .count());
        assertTrue(
                context.irBackend.getModulePool().stream()
                        .anyMatch(compiled ->
                                compiled.project().equals(module.owner().name())
                                        && compiled.pathSegments()
                                                .asList()
                                                .equals(module.segments())));
    }

    private static Map<Integer, String> compileVariant(Path root, String language, boolean play)
            throws IOException {
        var manifest = root.resolve("prometeu.json");
        var text = MANIFEST.formatted(language);
        Files.writeString(manifest, text);

        final BuilderPipelineContext context;
        try {
            context = compile(root, play);
        } catch (BuildException failure) {
            throw new AssertionError(
                    "Unexpected compiler diagnostics: "
                            + failure.getDiagnostics().stream()
                                    .map(issue -> issue.getCode() + ": " + issue.getMessage())
                                    .toList(),
                    failure);
        }

        assertEquals(text, Files.readString(manifest));
        var projected = context.assetSurface.assets().stream().toList();
        var objects =
                projected.stream()
                        .filter(asset -> "GameObjectDef".equals(asset.romModel()))
                        .toList();
        assertEquals(
                List.of("instance", "occurrence-peer"),
                objects.stream().map(asset -> asset.romValues().get("id")).toList());
        var rootConfigs =
                assertInstanceOf(Map.class, objects.getFirst().romValues().get("configs"));
        var configRef = assertInstanceOf(AssetTarget.class, rootConfigs.get("ReaderDef"));
        var config =
                projected.stream()
                        .filter(asset -> asset.assetId() == configRef.assetId())
                        .findFirst()
                        .orElseThrow();
        assertFalse(config.visibleToSource());
        assertEquals(Map.of("ticks", 37, "peerObject", 1), config.romValues());

        var records = context.irBackend.getRomAssets();
        var bytes =
                records.stream()
                        .filter(asset -> asset.assetId() == configRef.assetId())
                        .findFirst()
                        .orElseThrow()
                        .bytes();
        var fields = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(37, fields.getInt());
        assertEquals(1, fields.getInt());
        var image = new TreeMap<Integer, String>();
        records.forEach(
                asset -> image.put(asset.assetId(), HexFormat.of().formatHex(asset.bytes())));
        return image;
    }

    private static BuilderPipelineContext compile(Path root, boolean play) {
        var context =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, root.toString()));
        if (play)
            context.scenePlay =
                    new ScenePlayComposition(List.of(new ScenePlayComposition.Row("Lab", true)));
        RustBackendPipeline.create().compile(context, LogAggregator.empty());
        return context;
    }

    private static void writeProject(Path root) throws IOException {
        var src = Files.createDirectories(root.resolve("src"));
        Files.writeString(src.resolve("mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                src.resolve("main.pbs"),
                """
                import { SceneDef } from @core:scene;
                import { GameObjectDef } from @core:scene/arena;
                [Behaviour(name="Reader")]
                rom ReaderDef {
                    ticks: int = 5;
                    [BehaviourRef(target="Peer")]
                    peerObject: int;
                }
                [Behaviour(name="Peer")]
                rom PeerDef {}
                [Frame] fn frame() -> void { let definition = assets.lab; let objects = definition.objects; }
                """);
        Files.writeString(
                Files.createDirectories(root.resolve("assets/.prometeu")).resolve("index.json"),
                """
                {"assets":[{"asset_id":10,"root":"lab"}]}
                """);
        Files.writeString(
                Files.createDirectories(root.resolve("assets/lab")).resolve("asset.json"),
                """
                {"type":"rom","model":"SceneDef","authoring":{"scene":"Lab"}}
                """);
        Files.writeString(
                Files.createDirectories(root.resolve("scenes")).resolve("Lab.json"),
                """
                {"gameObjects":[{"id":"instance","name":"Rig","prefab":"00000000-0000-0000-0000-000000000001",
                  "prefabIds":{"source-peer":"occurrence-peer"}}]}
                """);
        Files.writeString(
                Files.createDirectories(root.resolve("prefabs"))
                        .resolve("00000000-0000-0000-0000-000000000001.json"),
                PREFAB);
    }
}
