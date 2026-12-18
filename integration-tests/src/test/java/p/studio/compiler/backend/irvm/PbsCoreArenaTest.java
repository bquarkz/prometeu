package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.FrontendRegistryService;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.messages.BuilderPipelineConfig;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.test.RustBackendPipeline;
import p.studio.utilities.logs.LogAggregator;

class PbsCoreArenaTest {
    @ParameterizedTest
    @ValueSource(strings = {"", "\"language\":\"\",", "\"language\":\"pbs\","})
    void playImageIncludesUnloadedMembersAndExcludesRemovedArenas(
            String languageField, @TempDir Path root) throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"membership","version":"1.0.0",%s"stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """
                        .formatted(languageField));
        var src = Files.createDirectories(root.resolve("src"));
        Files.writeString(src.resolve("mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(src.resolve("main.pbs"), "[Frame] fn frame() -> void {}");
        var presentation = ProjectSceneFiles.create(root, "Presentation");
        var workshop = ProjectSceneFiles.create(root, "Oficina");
        ProjectSceneFiles.create(root, "Removed");
        var rows =
                new ScenePlayComposition(List.of())
                        .change(workshop.name(), true)
                        .change(presentation.name(), true)
                        .change(workshop.name(), false);
        var context =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, root.toString()));
        context.scenePlay = rows;
        RustBackendPipeline.create().compile(context, LogAggregator.empty());

        assertSame(
                FrontendRegistryService.getDefaultProvider(),
                context.resolvedWorkspace.frontendProvider());
        var surface = context.assetSurface;
        var definitions =
                surface.assets().stream().filter(a -> "SceneDef".equals(a.romModel())).toList();
        assertEquals(
                Set.of("Presentation", "Oficina"),
                definitions.stream()
                        .map(a -> a.romValues().get("name"))
                        .collect(Collectors.toSet()));
        int first =
                definitions.stream()
                        .filter(a -> "Presentation".equals(a.romValues().get("name")))
                        .findFirst()
                        .orElseThrow()
                        .assetId();
        var manifest =
                surface.assets().stream()
                        .filter(a -> "ScenePlayDef".equals(a.romModel()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(Set.of("initial"), manifest.romValues().keySet());
        assertEquals(
                List.of(new FESurfaceContext.AssetTarget(first, true, "SceneDef")),
                manifest.romValues().get("initial"));
        assertTrue(
                context.irBackend.getRomAssets().stream()
                        .anyMatch(record -> record.assetId() == manifest.assetId()));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"", "\"language\":\"\",", "\"language\":\"   \",", "\"language\":\"pbs\","})
    void publishesAnAuthoredHierarchyWithoutGameSpecificModels(
            String languageField, @TempDir Path root) throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"yard","version":"1.0.0",%s"stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """
                        .formatted(languageField));
        Files.writeString(
                Files.createDirectories(root.resolve("assets/.prometeu")).resolve("index.json"),
                """
                {"schema_version":1,"next_asset_id":2,"assets":[{"asset_id":1,"root":"yard","included_in_build":true}]}
                """);
        Files.writeString(
                Files.createDirectories(root.resolve("assets/yard")).resolve("asset.json"),
                """
                {"type":"rom","model":"SceneDef","authoring":{"scene":"Yard"}}
                """);
        Files.writeString(
                Files.createDirectories(root.resolve("scenes")).resolve("Yard.json"),
                """
                {"gameObjects":[{"id":"r","name":"Root","children":[{"id":"s","name":"Sensor",
                  "transform":{"x":-123,"y":2147483647}}]}]}
                """);
        var src = Files.createDirectories(root.resolve("src"));
        Files.writeString(src.resolve("mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                src.resolve("main.pbs"),
                """
                import { SceneDef } from @core:scene;
                import { GameObjectDef } from @core:scene/arena;
                [Frame] fn frame() -> void {
                    let definition = assets.yard;
                    if let index = definition.slots["s"] { let child = definition.objects[index]; }
                }
                """);
        var context =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, root.toString()));
        RustBackendPipeline.create().compile(context, LogAggregator.stdout());
        assertSame(
                FrontendRegistryService.getDefaultProvider(),
                context.resolvedWorkspace.frontendProvider());
        var records = context.irBackend.getRomAssets();
        var assets = context.assetSurface.assets().stream().toList();
        assertEquals(5, records.size());
        var scenes = assets.stream().filter(asset -> "SceneDef".equals(asset.romModel())).toList();
        var objects =
                assets.stream().filter(asset -> "GameObjectDef".equals(asset.romModel())).toList();
        var vectors = assets.stream().filter(asset -> "Vec2Def".equals(asset.romModel())).toList();
        assertEquals(1, scenes.size());
        assertTrue(scenes.getFirst().visibleToSource());
        assertEquals(1, scenes.getFirst().assetId());
        assertEquals(2, objects.size());
        assertEquals(2, vectors.size());
        assertTrue(objects.stream().noneMatch(Addressable::visibleToSource));
        assertTrue(vectors.stream().noneMatch(Addressable::visibleToSource));
        assertEquals(
                assets.stream().map(Addressable::assetId).collect(Collectors.toSet()),
                records.stream().map(record -> record.assetId()).collect(Collectors.toSet()));
        assertEquals(
                List.of("r", "s"),
                objects.stream().map(asset -> asset.romValues().get("id")).toList());
        var positionIds = new HashSet<Integer>();
        for (int i = 0; i < objects.size(); i++) {
            var object = objects.get(i);
            var position =
                    assertInstanceOf(
                            FESurfaceContext.AssetTarget.class,
                            object.romValues().get("localPosition"));
            assertTrue(
                    positionIds.add(position.assetId()),
                    "each GameObject owns its position record");
            var vector =
                    vectors.stream()
                            .filter(asset -> asset.assetId() == position.assetId())
                            .findFirst()
                            .orElseThrow();
            assertEquals("Vec2Def", position.romModel());
            var objectBytes =
                    records.stream()
                            .filter(record -> record.assetId() == object.assetId())
                            .findFirst()
                            .orElseThrow()
                            .bytes();
            assertEquals(
                    position.assetId(),
                    ByteBuffer.wrap(objectBytes).order(ByteOrder.LITTLE_ENDIAN).getInt(28));
            var bytes =
                    records.stream()
                            .filter(record -> record.assetId() == vector.assetId())
                            .findFirst()
                            .orElseThrow()
                            .bytes();
            var components = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(
                    i == 0 ? 0 : -123,
                    components.getInt(),
                    "X is a signed pixel coordinate in ROM");
            assertEquals(
                    i == 0 ? 0 : Integer.MAX_VALUE,
                    components.getInt(),
                    "Y uses the full i32 range");
        }
    }

    @Test
    void independentGameCanLoadItsOwnRegisteredBank(@TempDir Path root) throws Exception {
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"training","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        var registry = Files.createDirectories(root.resolve("assets/.prometeu"));
        Files.writeString(
                registry.resolve("index.json"),
                """
                {"schema_version":1,"next_asset_id":8,"assets":[{"asset_id":7,"root":"course","included_in_build":true}]}
                """);
        var bank = Files.createDirectories(root.resolve("assets/course"));
        Files.writeString(bank.resolve("asset.json"), "{\"type\":\"scene_bank\"}");
        var src = Files.createDirectories(root.resolve("src"));
        Files.writeString(src.resolve("mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(
                src.resolve("main.pbs"),
                """
                import { ArenaGameplay, ManualScene, ScenePhase } from @core:scene;
                declare struct Course() {}
                implements ArenaGameplay for Course using course {
                    fn prepare() -> bool { return true; }
                    fn play_frame() -> bool { return true; }
                }
                declare global arena: ManualScene = new ManualScene.make();
                declare global course: Course = new Course();
                [Frame] fn frame() -> void {
                    if arena.state() == ScenePhase.Idle {
                        let bank = assets.course;
                        arena.load(bank, 0);
                    } else { arena.advance(course, true); }
                }
                """);
        var context =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, root.toString()));
        var compiled = RustBackendPipeline.create().compile(context, LogAggregator.stdout());
        assertTrue(compiled.bytecodeBytes().length > 0);
    }
}
