package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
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
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.utilities.logs.LogAggregator;

class PbsArenaSchemaProjectionTest {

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
    void managedSceneReachesBackend(@TempDir Path root) throws IOException {
        writeProject(root);
        Files.writeString(root.resolve("prometeu.json"), MANIFEST.formatted(PBS));
        try {
            compile(root, true);
            fail("backend must not run");
        } catch (BuildException e) {
            fail(
                    e.getDiagnostics().stream()
                            .map(issue -> issue.getCode() + ": " + issue.getMessage())
                            .toList()
                            .toString());
        } catch (AssertionError expected) {
            assertEquals("backend must not run", expected.getMessage());
        }
    }

    @Test
    void managedSceneAcceptsActivationHooks(@TempDir Path root) throws IOException {
        writeProject(root);
        Files.writeString(root.resolve("prometeu.json"), MANIFEST.formatted(PBS));
        Files.writeString(
                root.resolve("scenes/Lab.json"),
                "{\"gameObjects\":[{\"id\":\"a\",\"name\":\"Actor\",\"behaviours\":[\"Actor\"]}]}");
        Files.writeString(
                root.resolve("src/main.pbs"),
                "fn frame() -> void { let definition = assets.lab; }");
        var game = Files.createDirectories(root.resolve("src/game"));
        Files.writeString(game.resolve("mod.barrel"), "pub struct Actor; pub rom ActorDef;");
        Files.writeString(
                game.resolve("main.pbs"),
                """
                import { Enableable, Disableable } from @core:scene;
                import { GameObject, Behaviour } from @core:scene/arena;
                [Behaviour(name="Actor")] rom ActorDef {}
                declare struct Actor with Behaviour(owner: GameObject, settings: ActorDef) {
                    ctor attach(owner: GameObject, settings: ActorDef) { this.owner = owner; this.settings = settings; }
                }
                implements Enableable for Actor using actor { fn on_enable() -> int { return 0; } }
                implements Disableable for Actor using actor { fn on_disable() -> int { return 0; } }
                """);
        try {
            compile(root, true);
            fail("backend must not run");
        } catch (BuildException e) {
            fail(
                    e.getDiagnostics().stream()
                            .map(issue -> issue.getCode() + ": " + issue.getMessage())
                            .toList()
                            .toString());
        } catch (AssertionError expected) {
            assertEquals("backend must not run", expected.getMessage());
        }
    }

    @Test
    void fallbackRejectsMissingRequiredPrefabReference(@TempDir Path root) throws IOException {
        writeProject(root);
        var prefab = root.resolve("prefabs/00000000-0000-0000-0000-000000000001.json");
        Files.writeString(prefab, PREFAB.replace(",\"peerObject\":\"source-peer\"", ""));
        Files.writeString(root.resolve("prometeu.json"), MANIFEST.formatted(""));

        var failure = assertThrows(BuildException.class, () -> compile(root, false));

        assertTrue(
                failure.getDiagnostics().stream()
                        .anyMatch(issue ->
                                "E_ROM_AUTHORING".equals(issue.getCode())
                                        && issue.getMessage()
                                                .contains("instance.Reader.peerObject")),
                failure.getDiagnostics()::toString);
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
        BuilderPipelineService.INSTANCE
                .withBackend((ctx, logs) -> {
                    throw new AssertionError("backend must not run");
                })
                .compile(context, LogAggregator.empty());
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
