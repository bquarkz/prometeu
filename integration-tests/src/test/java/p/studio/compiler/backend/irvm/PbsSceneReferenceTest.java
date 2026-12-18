package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.BuildStack;
import p.studio.compiler.models.IRBackend;
import p.studio.compiler.models.ProjectDescriptor;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.services.PBSFrontendPhaseService;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.source.tables.ProjectTable;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.test.PbxInspector;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

class PbsSceneReferenceTest {
    @TempDir Path temp;

    @Test
    void ordinaryStructPropertyPreservesConstructionAndAliases() throws Exception {
        PbsStructuredValuesTest.compile(
                "native-transform-property",
                """
                [BuiltinType(name="vec2",version=1)] declare builtin type Vec2(pub x: float, pub y: float) {}
                declare struct Transform2D(pub mut position: Vec2, pub parent: optional Transform2D) {
                  fn __position_read() -> Vec2 { return new Vec2(this.position.x + 1.0, this.position.y); }
                  fn __position_write(value: Vec2) { this.position = new Vec2(value.x + 10.0, value.y); }
                }
                declare service Probe {
                  fn main() -> int {
                    let transform = new Transform2D(new Vec2(1.0, 2.0), none);
                    let alias = transform;
                    alias.position = new Vec2(42.0, 6.0);
                    return transform.position.x as int;
                  }
                }
                """);
    }

    @Test
    void sceneChurnFixtureEmitsPbx() throws Exception {
        var root = temp.resolve("scene-churn");
        var sourceRoot = root.resolve("src");
        var module = sourceRoot.resolve("app");
        Files.createDirectories(module);
        var source = module.resolve("main.pbs");
        var barrel = module.resolve("mod.barrel");
        Files.writeString(
                source,
                """
                import { Scene } from @sdk:scene;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                [Frame] fn frame() -> void {
                  Gfx.clear(Color.rgba(0, 0, 0, 255));
                  let opened = Scene.open();
                  let target = Scene.entity_create_root(opened.arena, 0, 0.0, 0.0);
                  let good: bool = opened.status == 0 && target.status == 0;
                  let targetRenderer = Scene.renderer_create(target.entity, 0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0, 0);
                  if targetRenderer.status != 0 { good = false; }
                  let initial = Scene.sprite_set(targetRenderer.renderer, true, 1, 2, 0, 0, 0, 0.0, 0.0, 0.0, 0.0, false, false);
                  if initial != 0 { good = false; }
                  for i: int from 1 until 4096 {
                    let entity = Scene.entity_create_root(opened.arena, i, 0.0, 0.0);
                    let renderer = Scene.renderer_create(entity.entity, 0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0, 0);
                    let set = Scene.sprite_set(renderer.renderer, true, 1, 2, i, 0, 0, 0.0, 0.0, 0.0, 0.0, false, false);
                    if entity.status != 0 || renderer.status != 0 || set != 0 { good = false; }
                  }
                  for j: int from 0 until 4096 {
                    let bank: int = -1;
                    if j % 2 == 1 { bank = 4096; }
                    let set = Scene.sprite_set(targetRenderer.renderer, true, 1, 2, bank, 0, 0, 0.0, 0.0, 0.0, 0.0, false, false);
                    if set != 0 { good = false; }
                  }
                  let selection = Scene.query_sprites(opened.arena);
                  let count = Scene.count_sprites(selection.selection, 4096);
                  let released = Scene.result_release(selection.selection);
                  let closed = Scene.close(opened.arena);
                  if good && selection.status == 0 && count.status == 0 && count.count == 1 && released == 0 && closed == 0 {
                    Gfx.fill_rect(0, 0, 1, 1, Color.rgba(31, 63, 127, 255));
                  }
                }
                """);
        Files.writeString(barrel, "pub fn frame() -> void;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.from(sourceRoot))
                                .build());
        for (var path : List.of(source, barrel)) {
            var attrs = Files.readAttributes(path, BasicFileAttributes.class);
            files.register(
                    new SourceHandle(
                            project,
                            root.relativize(path),
                            path,
                            attrs.size(),
                            attrs.lastModifiedTime().toMillis(),
                            SourceProviderFactory.filesystem()));
        }
        var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.from(project)),
                        1,
                        AppMode.Game);
        var diagnostics = DiagnosticSink.empty();
        var ir =
                new PBSFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        var entry =
                ir.getExecutableFunctions().stream()
                        .filter(fn -> fn.callableName().equals("frame"))
                        .findFirst()
                        .orElseThrow();
        var executable =
                IRBackend.builder()
                        .entryPointCallableName(entry.callableName())
                        .entryPointModuleId(entry.moduleId())
                        .executableFunctions(ir.getExecutableFunctions())
                        .globals(ir.getGlobals())
                        .registry(ir.getRegistry())
                        .intrinsicPool(ir.getIntrinsicPool())
                        .callableSignatures(ir.getCallableSignatures())
                        .build();
        var pbx = RustFixtureCompiler.compile(executable);
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.write(directory.resolve("pbs-scene-workload-4096-churn.pbx"), pbx);
    }

    @Test
    void sceneWorkloadFixturesEmitPbx() throws Exception {
        for (int count : new int[] {384, 512, 4096})
            for (boolean reverse : new boolean[] {false, true}) {
                var root = temp.resolve("workload-" + count + "-" + reverse);
                var sourceRoot = root.resolve("src");
                var module = sourceRoot.resolve("app");
                Files.createDirectories(module);
                var source = module.resolve("main.pbs");
                var barrel = module.resolve("mod.barrel");
                var expression = reverse ? count + " - i - 1" : "i";
                Files.writeString(
                        source,
                        """
                        import { Scene } from @sdk:scene;
                        import { Gfx } from @sdk:gfx;
                        import { Color } from @core:color;
                        [Frame] fn frame() -> void {
                          Gfx.clear(Color.rgba(0, 0, 0, 255));
                          let opened = Scene.open();
                          let good: bool = opened.status == 0;
                          for i: int from 0 until %d {
                            let ordinal: int = %s;
                            let created = Scene.entity_create_root(opened.arena, ordinal, 1.0, 2.0);
                            if created.status != 0 { good = false; }
                            let renderer = Scene.renderer_create(created.entity, 0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0, 0);
                            if renderer.status != 0 { good = false; }
                            let written = Scene.sprite_set(renderer.renderer, true, 1, 2, ordinal, 0, 0, 0.0, 0.0, 0.0, 0.0, false, false);
                            if written != 0 { good = false; }
                          }
                          let selection = Scene.query_sprites(opened.arena);
                          let counted = Scene.count_sprites(selection.selection, 0);
                          let released = Scene.result_release(selection.selection);
                          let closed = Scene.close(opened.arena);
                          if good && selection.status == 0 && counted.status == 0 && counted.count == 1 && released == 0 && closed == 0 {
                            Gfx.fill_rect(0, 0, 1, 1, Color.rgba(31, 63, 127, 255));
                          }
                        }
                        """
                                .formatted(count, expression));
                Files.writeString(barrel, "pub fn frame() -> void;");
                var projects = new ProjectTable();
                var files = new FileTable(1);
                var project =
                        projects.register(
                                ProjectDescriptor.builder()
                                        .rootPath(root)
                                        .name("app")
                                        .version("1.0.0")
                                        .sourceRoots(ReadOnlyList.from(sourceRoot))
                                        .build());
                for (var path : List.of(source, barrel)) {
                    var attrs = Files.readAttributes(path, BasicFileAttributes.class);
                    files.register(
                            new SourceHandle(
                                    project,
                                    root.relativize(path),
                                    path,
                                    attrs.size(),
                                    attrs.lastModifiedTime().toMillis(),
                                    SourceProviderFactory.filesystem()));
                }
                var ctx =
                        new FrontendPhaseContext(
                                projects,
                                files,
                                new BuildStack(ReadOnlyList.from(project)),
                                1,
                                AppMode.Game);
                var diagnostics = DiagnosticSink.empty();
                var ir =
                        new PBSFrontendPhaseService()
                                .compile(
                                        ctx,
                                        diagnostics,
                                        LogAggregator.empty(),
                                        BuildingIssueSink.empty());
                assertFalse(
                        diagnostics.hasErrors(),
                        () ->
                                diagnostics.stream()
                                        .map(d -> d.getCode() + ":" + d.getMessage())
                                        .toList()
                                        .toString());
                var entry =
                        ir.getExecutableFunctions().stream()
                                .filter(fn -> fn.callableName().equals("frame"))
                                .findFirst()
                                .orElseThrow();
                var executable =
                        IRBackend.builder()
                                .entryPointCallableName(entry.callableName())
                                .entryPointModuleId(entry.moduleId())
                                .executableFunctions(ir.getExecutableFunctions())
                                .globals(ir.getGlobals())
                                .registry(ir.getRegistry())
                                .intrinsicPool(ir.getIntrinsicPool())
                                .callableSignatures(ir.getCallableSignatures())
                                .build();
                var pbx = RustFixtureCompiler.compile(executable);
                var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
                Files.createDirectories(directory);
                Files.write(
                        directory.resolve(
                                "pbs-scene-workload-"
                                        + count
                                        + "-"
                                        + (reverse ? "reverse" : "ascending")
                                        + ".pbx"),
                        pbx);
            }
    }

    @Test
    void installedSceneSdkProjectEmitsPbx() throws Exception {
        var root = temp.resolve("scene");
        var sourceRoot = root.resolve("src");
        var module = sourceRoot.resolve("app");
        Files.createDirectories(module);
        var source = module.resolve("main.pbs");
        var barrel = module.resolve("mod.barrel");
        Files.writeString(
                source,
                """
                import { Scene, SceneRef } from @sdk:scene;
                import { Gfx } from @sdk:gfx;
                import { Color } from @core:color;
                fn garbage() { let discarded: array<int> = new array(1); }
                fn gcCollect() { let marker = 314159; }
                [Frame] fn frame() -> void {
                  let opened = Scene.open();
                  let created = Scene.entity_create_root(opened.arena, 0, 1.0, 2.0);
                  let aliases: array<SceneRef> = new array(1);
                  aliases[0] = created.entity;
                  for i: int from 0 until 1100 { garbage(); }
                  gcCollect();
                  let alias = aliases[0] else opened.arena;
                  Scene.position_set(alias, 5.0, 6.0);
                  let observed = Scene.position_read(alias);
                  let renderer = Scene.renderer_create(alias, 0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0, 0);
                  Scene.sprite_set(renderer.renderer, true, 11, 12, 13, 14, 15, 1.0, 2.0, 3.0, 4.0, true, false);
                  let visual = Scene.sprite_read(renderer.renderer);
                  let selection = Scene.query_sprites(opened.arena);
                  let count = Scene.count_sprites(selection.selection, 13);
                  Scene.position_set(alias, 7.0, 8.0);
                  let stale = Scene.count_sprites(selection.selection, 13);
                  let released = Scene.result_release(selection.selection);
                  let closed = Scene.close(opened.arena);
                  if observed.status == 0 && observed.x == 5.0 && observed.y == 6.0 && visual.status == 0 && visual.present && visual.ids.glyph == 11 && visual.ids.bank == 13 && visual.geometry.offset_y == 4.0 && visual.flips.flip_x && count.status == 0 && count.count == 1 && stale.status == 6 && released == 0 && closed == 0 {
                    Gfx.fill_rect(0, 0, 1, 1, Color.rgba(31, 63, 127, 255));
                  }
                }
                """);
        Files.writeString(barrel, "pub fn frame() -> void;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.from(sourceRoot))
                                .build());
        for (var path : List.of(source, barrel)) {
            var attrs = Files.readAttributes(path, BasicFileAttributes.class);
            files.register(
                    new SourceHandle(
                            project,
                            root.relativize(path),
                            path,
                            attrs.size(),
                            attrs.lastModifiedTime().toMillis(),
                            SourceProviderFactory.filesystem()));
        }
        var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.from(project)),
                        1,
                        AppMode.Game);
        var diagnostics = DiagnosticSink.empty();
        var ir =
                new PBSFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        var entry =
                ir.getExecutableFunctions().stream()
                        .filter(fn -> fn.callableName().equals("frame"))
                        .findFirst()
                        .orElseThrow();
        var executable =
                IRBackend.builder()
                        .entryPointCallableName(entry.callableName())
                        .entryPointModuleId(entry.moduleId())
                        .executableFunctions(ir.getExecutableFunctions())
                        .globals(ir.getGlobals())
                        .registry(ir.getRegistry())
                        .intrinsicPool(ir.getIntrinsicPool())
                        .callableSignatures(ir.getCallableSignatures())
                        .build();
        var modulePbx =
                RustFixtureCompiler.withTestSafepoint(RustFixtureCompiler.compile(executable));
        var directory = Path.of(System.getProperty("pbs.registryConformanceDirectory"));
        Files.createDirectories(directory);
        Files.write(directory.resolve("pbs-scene-sdk-project.pbx"), modulePbx);
    }

    @Test
    void sceneReferenceUsesNativeCarrierThroughHostcalls() throws Exception {
        var module =
                PbsStructuredValuesTest.compile(
                        "scene-native-ref",
                        """
                        [SdkSceneRef]
                        [StdlibFactoryOnly]
                        declare struct SceneRef() {}
                        declare host NativeScene {
                          [Host(module = "scene_arena", name = "open", version = 1)] [Capability(name = "scene")]
                          fn open() -> (status: int, arena: SceneRef);
                          [Host(module = "scene_arena", name = "entity_create_root", version = 1)] [Capability(name = "scene")]
                          fn create(arena: SceneRef, ordinal: int, x: float, y: float) -> (status: int, entity: SceneRef);
                          [Host(module = "scene_arena", name = "position_set", version = 1)] [Capability(name = "scene")]
                          fn set(entity: SceneRef, x: float, y: float) -> int;
                          [Host(module = "scene_arena", name = "position_read", version = 1)] [Capability(name = "scene")]
                          fn read(entity: SceneRef) -> (status: int, x: float, y: float);
                        }
                        declare service Probe {
                          fn main() -> int {
                            let opened = NativeScene.open();
                            let created = NativeScene.create(opened.arena, 0, 1.0, 2.0);
                            let refs: array<SceneRef> = new array(1);
                            refs[0] = created.entity;
                            let alias = refs[0] else created.entity;
                            NativeScene.set(alias, 5.0, 6.0);
                            let position = NativeScene.read(alias);
                            return position.status;
                          }
                        }
                        """);
        var types = PbxInspector.inspect(module).path("types");
        assertTrue(
                StreamSupport.stream(types.spliterator(), false)
                        .anyMatch(type ->
                                type.path("kind").asText().equals("Builtin(BuiltinId(28))")),
                types.toString());
    }
}
