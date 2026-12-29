package p.studio.compiler.services;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.animation.AnimationDocument;
import p.animation.AnimationSource;
import p.animation.GlyphBankLayout;
import p.studio.AppMode;
import p.studio.api.project.ScenePlayComposition;
import p.studio.compiler.irbackend.protobuf.IRBackendProtobufCodec;
import p.studio.compiler.lifecycle.LifecycleAssemblerService;
import p.studio.compiler.messages.Addressable;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FESurfaceContext;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.messages.HostAdmissionContext;
import p.studio.compiler.models.*;
import p.studio.compiler.models.registry.IRRegistry.Builtin;
import p.studio.compiler.pbs.PbsHostAdmissionErrors;
import p.studio.compiler.pbs.linking.PbsLinkErrors;
import p.studio.compiler.pbs.semantics.PbsSemanticsErrors;
import p.studio.compiler.pbs.stdlib.InterfaceModuleLoader;
import p.studio.compiler.pbs.stdlib.StdlibEnvironment;
import p.studio.compiler.pbs.stdlib.StdlibEnvironmentResolver;
import p.studio.compiler.pbs.stdlib.StdlibModuleSource;
import p.studio.compiler.source.diagnostics.ConsumedSources;
import p.studio.compiler.source.diagnostics.DiagnosticPhase;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;
import p.studio.compiler.source.tables.ProjectTable;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

class PbsFrontendPhaseServiceTest {

    @TempDir Path tempDir;

    @Test
    void buildReportsUnresolvedConstructionOnce() throws IOException {
        var root = tempDir.resolve("missing-construction");
        var src = root.resolve("src");
        var module = src.resolve("game");
        Files.createDirectories(module);
        var source = module.resolve("main.pbs");
        var barrel = module.resolve("mod.barrel");
        Files.writeString(source, "[Frame] fn frame() -> void { let x = new Missing(); }");
        Files.writeString(barrel, "");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(src)))
                                .build());
        for (var path : List.of(source, barrel)) registerFile(project, root, path, files);
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendPhaseService()
                .compile(
                        new FrontendPhaseContext(
                                projects,
                                files,
                                new BuildStack(ReadOnlyList.wrap(List.of(project))),
                                AppMode.Game),
                        diagnostics,
                        LogAggregator.empty(),
                        BuildingIssueSink.empty());
        assertEquals(
                1,
                diagnostics.stream()
                        .filter(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE"))
                        .count());
        assertEquals(
                0,
                diagnostics.stream().filter(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")).count());
    }

    @Test
    void mixinCannotSeeUnexportedSiblingHelper() throws IOException {
        var root = tempDir.resolve("mixin-sibling-private");
        var src = root.resolve("src");
        var base = src.resolve("base");
        var game = src.resolve("game");
        Files.createDirectories(base);
        Files.createDirectories(game);
        var mixin = base.resolve("mixin.pbs");
        var privateSource = base.resolve("private.pbs");
        var baseBarrel = base.resolve("mod.barrel");
        var main = game.resolve("main.pbs");
        var gameBarrel = game.resolve("mod.barrel");
        Files.writeString(mixin, "declare mixin Root { fn invoke() -> int { return helper(); } }");
        Files.writeString(privateSource, "fn helper() -> int { return 1; }");
        Files.writeString(baseBarrel, "pub mixin Root;");
        Files.writeString(
                main,
                "import { Root } from @app:base; declare struct Actor with Root; [Frame] fn frame() -> void { let x = new Actor(); let y = x.invoke(); }");
        Files.writeString(gameBarrel, "pub struct Actor;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(src)))
                                .build());
        for (var path : List.of(mixin, privateSource, baseBarrel, main, gameBarrel))
            registerFile(project, root, path, files);
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendPhaseService()
                .compile(
                        new FrontendPhaseContext(
                                projects,
                                files,
                                new BuildStack(ReadOnlyList.wrap(List.of(project))),
                                AppMode.Game),
                        diagnostics,
                        LogAggregator.empty(),
                        BuildingIssueSink.empty());
        assertTrue(
                diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNKNOWN_NAME")),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void inheritedMixinUsesPrivateHelperFromItsOwnModule() throws IOException {
        var root = tempDir.resolve("mixin-private");
        var src = root.resolve("src");
        var base = src.resolve("base");
        var game = src.resolve("game");
        Files.createDirectories(base);
        Files.createDirectories(game);
        var baseSource = base.resolve("base.pbs");
        var baseBarrel = base.resolve("mod.barrel");
        var gameSource = game.resolve("main.pbs");
        var gameBarrel = game.resolve("mod.barrel");
        Files.writeString(
                baseSource,
                "fn helper() -> int { return 1; } declare mixin Root { fn invoke() -> int { return helper(); } }");
        Files.writeString(baseBarrel, "pub mixin Root;");
        Files.writeString(
                gameSource,
                "import { Root } from @app:base; fn helper() -> bool { return true; } declare struct Actor with Root; fn run() -> int { let x = new Actor(); return x.invoke(); } [Frame] fn frame() -> void { let x = run(); }");
        Files.writeString(gameBarrel, "pub struct Actor; pub fn run() -> int;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(src)))
                                .build());
        for (var path : List.of(baseSource, baseBarrel, gameSource, gameBarrel))
            registerFile(project, root, path, files);
        var context =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        AppMode.Game);
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendPhaseService()
                .compile(context, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertFalse(
                diagnostics.hasErrors(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void inheritedContractBindingsAreVisibleToSiblingFiles() throws IOException {
        var projectRoot = tempDir.resolve("mixin-siblings");
        var sourceRoot = projectRoot.resolve("src");
        var base = sourceRoot.resolve("base");
        var game = sourceRoot.resolve("game");
        Files.createDirectories(base);
        Files.createDirectories(game);
        var baseSource = base.resolve("base.pbs");
        var baseBarrel = base.resolve("mod.barrel");
        var actorSource = game.resolve("actor.pbs");
        var useSource = game.resolve("use.pbs");
        var gameBarrel = game.resolve("mod.barrel");
        Files.writeString(
                baseSource,
                "declare mixin Root; declare contract Marker {} sealed implements Marker for Root using value {}");
        Files.writeString(baseBarrel, "pub mixin Root; pub contract Marker;");
        Files.writeString(
                actorSource, "import { Root } from @app:base; declare struct Actor with Root;");
        Files.writeString(
                useSource,
                "fn make_actor() -> Actor { return new Actor(); } [Frame] fn frame() -> void { let actor = make_actor(); }");
        Files.writeString(gameBarrel, "pub struct Actor; pub fn make_actor() -> Actor;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());
        for (var path : List.of(baseSource, baseBarrel, actorSource, useSource, gameBarrel))
            registerFile(project, projectRoot, path, files);
        var context =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        AppMode.Game);
        var diagnostics = DiagnosticSink.empty();
        new PbsFrontendPhaseService()
                .compile(context, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertFalse(
                diagnostics.hasErrors(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void shouldPropagateBackendOwnedAssetSurfaceIntoPbsFrontendCompilation() throws IOException {
        final var projectRoot = tempDir.resolve("project-assets");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("main");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                [Frame]
                fn frame() -> void {
                  let asset: Addressable = assets.ui.panel;
                  let bank: Addressable = @@assets.audio.storm-eagle;
                  let kick: int = @@assets.audio.storm-eagle/sound:low-kick;
                  return;
                }
                """);
        Files.writeString(modBarrel, "pub fn frame() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("core")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game,
                        HostAdmissionContext.permissiveDefault(),
                        new FESurfaceContext(
                                ReadOnlyList.wrap(
                                        List.of(
                                                new Addressable("assets.ui.panel", 91),
                                                new Addressable(
                                                        "assets.audio.storm-eagle",
                                                        27,
                                                        null,
                                                        Map.of(),
                                                        Map.of(),
                                                        "sound_bank",
                                                        true,
                                                        Map.of("sound:low-kick", 13))))));
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertEquals(
                0,
                diagnostics.errorCount(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        assertEquals(0, diagnostics.warningCount());
        final var frameFn =
                irBackend.getExecutableFunctions().stream()
                        .filter(function -> "frame".equals(function.callableName()))
                        .findFirst()
                        .orElseThrow();
        assertTrue(
                frameFn.instructions().stream()
                        .anyMatch(instruction ->
                                instruction.kind()
                                                == p.studio.compiler.models
                                                        .IRBackendExecutableFunction.InstructionKind
                                                        .PUSH_I32
                                        && "91".equals(instruction.label())));
        var constants =
                frameFn.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == IRBackendExecutableFunction.InstructionKind.PUSH_I32)
                        .map(instruction -> instruction.label())
                        .toList();
        assertTrue(constants.containsAll(List.of("27", "13")), constants.toString());
    }

    @Test
    void shouldKeepWarningsNonBlockingWhileLoweringExplicitDiscard() throws IOException {
        final var projectRoot = tempDir.resolve("project-ignored-values");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("main");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                fn pure() -> int { return 1; }

                [Frame]
                fn frame() -> void {
                  pure();
                  return;
                }
                """);
        Files.writeString(modBarrel, "pub fn frame() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("core")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertEquals(1, diagnostics.warningCount());
        assertEquals(0, diagnostics.errorCount());
        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode().equals(PbsSemanticsErrors.W_SEM_IGNORED_VALUE.name())));
        final var frameFn =
                irBackend.getExecutableFunctions().stream()
                        .filter(function -> "frame".equals(function.callableName()))
                        .findFirst()
                        .orElseThrow();
        assertTrue(
                frameFn.instructions().stream()
                        .anyMatch(instruction ->
                                instruction.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.POP));
    }

    @Test
    void shouldReportInvalidBarrelFilename() throws IOException {
        final var projectRoot = tempDir.resolve("project");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("math");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        final var invalidBarrel = modulePath.resolve("extra.barrel");
        Files.writeString(sourceFile, "fn run() -> int { return 1; }");
        Files.writeString(modBarrel, "pub fn run() -> int;");
        Files.writeString(invalidBarrel, "pub fn run() -> int;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("core")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);
        registerFile(projectId, projectRoot, invalidBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_INVALID_BARREL_FILENAME
                                                        .name())));
        assertEquals(0, irBackend.getFunctions().size());
    }

    @Test
    void shouldLowerOnlyModulesThatPassAdmissionGates() throws IOException {
        final var projectRoot = tempDir.resolve("project-mixed");
        final var sourceRoot = projectRoot.resolve("src");
        final var validModulePath = sourceRoot.resolve("valid");
        final var invalidModulePath = sourceRoot.resolve("invalid");
        Files.createDirectories(validModulePath);
        Files.createDirectories(invalidModulePath);

        final var validSource = validModulePath.resolve("source.pbs");
        final var validBarrel = validModulePath.resolve("mod.barrel");
        final var invalidSource = invalidModulePath.resolve("source.pbs");
        Files.writeString(
                validSource,
                """
                fn good(v: int) -> int {
                  return v;
                }
                """);
        Files.writeString(validBarrel, "pub fn good(v: int) -> int;");
        Files.writeString(
                invalidSource,
                """
                fn bad(v: int) -> int {
                  return v;
                }
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("core")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, validSource, fileTable);
        registerFile(projectId, projectRoot, validBarrel, fileTable);
        registerFile(projectId, projectRoot, invalidSource, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode().equals(PbsLinkErrors.E_LINK_MISSING_BARREL.name())));
        assertEquals(1, irBackend.getFunctions().size());
        assertEquals("good", irBackend.getFunctions().getFirst().name());
    }

    @Test
    void shouldEmitCallFuncWithCalleeModuleIdentityFromResolvedTarget() throws IOException {
        final var projectRoot = tempDir.resolve("project-callsite-module-identity");
        final var sourceRoot = projectRoot.resolve("src");
        final var moduleAPath = sourceRoot.resolve("a");
        final var moduleBPath = sourceRoot.resolve("b");
        Files.createDirectories(moduleAPath);
        Files.createDirectories(moduleBPath);

        final var sourceA = moduleAPath.resolve("source.pbs");
        final var barrelA = moduleAPath.resolve("mod.barrel");
        Files.writeString(
                sourceA,
                """
                fn target() -> int {
                  return 1;
                }
                """);
        Files.writeString(barrelA, "pub fn target() -> int;");

        final var sourceB = moduleBPath.resolve("source.pbs");
        final var barrelB = moduleBPath.resolve("mod.barrel");
        Files.writeString(
                sourceB,
                """
                import { target } from @app:a;

                fn caller() -> int {
                  return target();
                }

                [Frame]
                fn frame() -> void {
                  caller();
                  return;
                }
                """);
        Files.writeString(
                barrelB,
                """
                pub fn caller() -> int;
                pub fn frame() -> void;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceA, fileTable);
        registerFile(projectId, projectRoot, barrelA, fileTable);
        registerFile(projectId, projectRoot, sourceB, fileTable);
        registerFile(projectId, projectRoot, barrelB, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertEquals(
                0,
                diagnostics.errorCount(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        assertEquals(1, diagnostics.warningCount());

        final var targetFn =
                irBackend.getExecutableFunctions().stream()
                        .filter(function -> "target".equals(function.callableName()))
                        .findFirst()
                        .orElseThrow();
        final var callerFn =
                irBackend.getExecutableFunctions().stream()
                        .filter(function -> "caller".equals(function.callableName()))
                        .findFirst()
                        .orElseThrow();
        final var callInstruction =
                callerFn.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.CALL_FUNC)
                        .findFirst()
                        .orElseThrow();

        assertNotNull(callInstruction.calleeModuleId());
        assertEquals(targetFn.moduleId().getIndex(), callInstruction.calleeModuleId().getIndex());
        assertTrue(callerFn.moduleId().getIndex() != callInstruction.calleeModuleId().getIndex());
    }

    @Test
    void shouldLowerAllSourcesWhenNoAdmissionErrorsExist() throws IOException {
        final var projectRoot = tempDir.resolve("project-valid");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("math");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                [Frame]
                fn frame() -> void { return; }
                fn sum(a: int, b: int) -> int { return a + b; }
                """);
        Files.writeString(
                modBarrel,
                """
                pub fn frame() -> void;
                pub fn sum(a: int, b: int) -> int;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("core")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(diagnostics.isEmpty());
        assertEquals(2, irBackend.getFunctions().size());
        assertTrue(
                irBackend.getExecutableFunctions().stream()
                        .anyMatch(function -> "frame".equals(function.callableName())));
        assertNotNull(irBackend.getLifecycleDeclaration());
        assertEquals(
                IRLifecycleCallableRole.FRAME_ROOT,
                irBackend.getLifecycleDeclaration().frameRoot().role());
        assertTrue(
                irBackend.getSyntheticFunctions().stream()
                        .noneMatch(function ->
                                function.kind()
                                        == IRSyntheticCallableKind.PUBLISHED_FRAME_WRAPPER));
    }

    @Test
    void shouldRequireExplicitFrameMarkerForExecutableProjects() throws IOException {
        final var projectRoot = tempDir.resolve("project-missing-frame-marker");
        final var sourceRoot = projectRoot.resolve("src");
        Files.createDirectories(sourceRoot);

        final var sourceFile = sourceRoot.resolve("main.pbs");
        final var modBarrel = sourceRoot.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                fn frame() -> void { return; }
                """);
        Files.writeString(modBarrel, "pub fn frame() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("main")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        new PbsFrontendPhaseService()
                .compile(ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors.E_SEM_MISSING_PROJECT_FRAME
                                                        .name())),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void shouldPublishSyntheticFrameWrapperAsEntrypointWhenLifecycleMarkersExist()
            throws IOException {
        final var projectRoot = tempDir.resolve("project-lifecycle-wrapper");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("game");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                declare global SCORE: int = 0;

                [Init]
                fn boot() -> void { return; }

                [Frame]
                fn frame() -> void { return; }
                """);
        Files.writeString(
                modBarrel,
                """
                pub fn boot() -> void;
                pub fn frame() -> void;
                pub global SCORE;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("core")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.isEmpty(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        assertNotNull(irBackend.getLifecycleDeclaration());
        assertEquals(
                IRLifecycleCallableRole.PROJECT_INIT,
                irBackend.getLifecycleDeclaration().projectInit().role());
        assertEquals(
                IRLifecycleCallableRole.FRAME_ROOT,
                irBackend.getLifecycleDeclaration().frameRoot().role());
        final var scoreGlobal =
                irBackend.getGlobals().stream()
                        .filter(global -> "SCORE".equals(global.name()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(IRGlobalVisibility.PUBLIC, scoreGlobal.visibility());
        assertTrue(
                irBackend.getGlobals().stream()
                        .noneMatch(global -> global.hiddenKind() == IRHiddenGlobalKind.BOOT_GUARD));
        assertTrue(
                irBackend.getSyntheticFunctions().stream()
                        .noneMatch(function ->
                                function.kind() == IRSyntheticCallableKind.MODULE_INIT
                                        || function.kind() == IRSyntheticCallableKind.PROJECT_INIT
                                        || function.kind()
                                                == IRSyntheticCallableKind
                                                        .PUBLISHED_FRAME_WRAPPER));
    }

    @Test
    void shouldSynthesizePositiveTopic19FixtureAcrossFileInitProjectInitAndFrame()
            throws IOException {
        final var projectRoot = tempDir.resolve("project-topic-19-positive");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("game");
        Files.createDirectories(modulePath);

        final var globalsSource = modulePath.resolve("globals.pbs");
        final var mainSource = modulePath.resolve("main.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                globalsSource,
                """
                declare global SCORE: int = 0;

                [Init]
                fn warmup() -> void { return; }
                """);
        Files.writeString(
                mainSource,
                """
                [Init]
                fn boot() -> void { return; }

                [Frame]
                fn frame() -> void { return; }
                """);
        Files.writeString(
                modBarrel,
                """
                pub fn warmup() -> void;
                pub fn boot() -> void;
                pub fn frame() -> void;
                pub global SCORE;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("core")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, globalsSource, fileTable);
        registerFile(projectId, projectRoot, mainSource, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.isEmpty(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        assertNotNull(irBackend.getLifecycleDeclaration());
        assertTrue(
                irBackend.getExecutableFunctions().stream()
                        .anyMatch(function ->
                                function.callableName().startsWith("__pbs.file_init$f")));
        assertEquals(
                1,
                irBackend
                        .getLifecycleDeclaration()
                        .modules()
                        .getFirst()
                        .fileInitFragments()
                        .size());
        assertEquals(
                IRLifecycleCallableRole.PROJECT_INIT,
                irBackend.getLifecycleDeclaration().projectInit().role());
        assertEquals(
                IRLifecycleCallableRole.FRAME_ROOT,
                irBackend.getLifecycleDeclaration().frameRoot().role());
        assertTrue(
                irBackend.getGlobals().stream()
                        .anyMatch(global ->
                                "SCORE".equals(global.name())
                                        && global.visibility() == IRGlobalVisibility.PUBLIC));
        assertTrue(
                irBackend.getGlobals().stream()
                        .noneMatch(global -> global.hiddenKind() == IRHiddenGlobalKind.BOOT_GUARD));
    }

    @Test
    void shouldPublishDependencyOrderedLifecycleModulesInsteadOfNameOrFileIdOrder()
            throws IOException {
        final var projectRoot = tempDir.resolve("project-lifecycle-dep-order");
        final var sourceRoot = projectRoot.resolve("src");
        final var zzzPath = sourceRoot.resolve("zzz");
        final var aaaPath = sourceRoot.resolve("aaa");
        Files.createDirectories(zzzPath);
        Files.createDirectories(aaaPath);

        final var zzzSource = zzzPath.resolve("source.pbs");
        final var zzzBarrel = zzzPath.resolve("mod.barrel");
        Files.writeString(
                zzzSource,
                """
                declare global WARM: int = 1;

                [Init]
                fn warmup() -> void { return; }
                """);
        Files.writeString(
                zzzBarrel,
                """
                pub fn warmup() -> void;
                pub global WARM;
                """);

        final var aaaSource = aaaPath.resolve("source.pbs");
        final var aaaBarrel = aaaPath.resolve("mod.barrel");
        Files.writeString(
                aaaSource,
                """
                import { warmup } from @app:zzz;

                [Init]
                fn boot() -> void {
                  warmup();
                  return;
                }

                [Frame]
                fn frame() -> void { return; }
                """);
        Files.writeString(
                aaaBarrel,
                """
                pub fn boot() -> void;
                pub fn frame() -> void;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, aaaSource, fileTable);
        registerFile(projectId, projectRoot, aaaBarrel, fileTable);
        registerFile(projectId, projectRoot, zzzSource, fileTable);
        registerFile(projectId, projectRoot, zzzBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertEquals(
                0,
                diagnostics.errorCount(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        final var declaration = irBackend.getLifecycleDeclaration();
        assertNotNull(declaration);
        assertEquals(2, declaration.modules().size());
        final var firstModule =
                irBackend.getModulePool().get(declaration.modules().get(0).moduleId().getIndex());
        final var secondModule =
                irBackend.getModulePool().get(declaration.modules().get(1).moduleId().getIndex());
        assertEquals("zzz", firstModule.pathSegments().getFirst());
        assertEquals("aaa", secondModule.pathSegments().getFirst());
        assertFalse(declaration.modules().get(0).fileInitFragments().isEmpty());
        assertEquals(IRLifecycleCallableRole.PROJECT_INIT, declaration.projectInit().role());
        assertEquals(IRLifecycleCallableRole.FRAME_ROOT, declaration.frameRoot().role());
        assertTrue(
                irBackend.getSyntheticFunctions().stream()
                        .noneMatch(function ->
                                function.kind() == IRSyntheticCallableKind.MODULE_INIT
                                        || function.kind() == IRSyntheticCallableKind.PROJECT_INIT
                                        || function.kind()
                                                == IRSyntheticCallableKind
                                                        .PUBLISHED_FRAME_WRAPPER));
    }

    @Test
    void shouldLowerOrdinaryExecutableSdkFunctions() throws IOException {
        final var projectRoot = tempDir.resolve("project-sdk-interface");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("gfx");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(sourceFile, "fn draw() -> int { return 1; }");
        Files.writeString(modBarrel, "pub fn draw() -> int;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("gfx-sdk")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .sourceKind(SourceKind.SDK_INTERFACE)
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertFalse(
                diagnostics.hasErrors(),
                diagnostics.stream().map(d -> d.getMessage()).toList().toString());
        assertEquals(0, irBackend.getFunctions().size());
        assertEquals(1, irBackend.getExecutableFunctions().size());
    }

    @Test
    void shouldParseReservedDeclarationsWhenSourceKindIsSdkInterface() throws IOException {
        final var projectRoot = tempDir.resolve("project-sdk-interface-reserved");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("gfx");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                [BuiltinType(name = "Color", version = 1)]
                declare builtin type Color(
                  pub r: int,
                  pub g: int,
                  pub b: int
                ) {
                  [IntrinsicCall(name = "color.pack", version = 1)]
                  fn pack() -> int;
                }
                declare host Gfx {
                  [Host(module = "gfx2d", name = "draw_pixel", version = 1)]
                  [Capability(name = "gfx2d")]
                  fn draw(x: int, y: int, color: Color) -> void;
                }
                """);
        Files.writeString(modBarrel, "");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("gfx-sdk")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .sourceKind(SourceKind.SDK_INTERFACE)
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_UNRESOLVED_BARREL_ENTRY
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode().equals(PbsLinkErrors.E_LINK_MISSING_BARREL.name())));
        assertEquals(0, irBackend.getFunctions().size());
    }

    @Test
    void hostSignatureCarriesBothCapabilitiesWithoutComposerImport() throws IOException {
        final var root = tempDir.resolve("multi-cap-sdk");
        final var module = root.resolve("src/lab");
        Files.createDirectories(module);
        final var source = module.resolve("source.pbs");
        final var barrel = module.resolve("mod.barrel");
        Files.writeString(
                source,
                """
                declare host Lab {
                    [Host(module = "scene_arena", name = "renderer_emit_world", version = 1)]
                    [Capability(name = "scene")] [Capability(name = "composer")]
                    fn draw() -> int;
                }
                """);
        Files.writeString(barrel, "");
        final var projects = new ProjectTable();
        final var files = new FileTable(1);
        final var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("lab")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(root.resolve("src"))))
                                .sourceKind(SourceKind.SDK_INTERFACE)
                                .build());
        registerFile(project, root, source, files);
        registerFile(project, root, barrel, files);
        final var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();
        final var ir =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        assertEquals(
                Set.of("scene", "composer"),
                new HashSet<>(ir.getReservedMetadata().requiredCapabilities().asList()));
        assertEquals(
                Set.of("scene", "composer"),
                new HashSet<>(
                        ir.getReservedMetadata()
                                .hostMethodBindings()
                                .get(0)
                                .requiredCapabilities()
                                .asList()));
    }

    @Test
    void shouldResolveReservedImportsThroughStdlibResolverForSelectedMajor() throws IOException {
        final var projectRoot = tempDir.resolve("project-stdlib");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Gfx } from @sdk:gfx;
                fn use() -> int { return 1; }
                """);
        Files.writeString(modBarrel, "pub fn use() -> int;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var stdlibModule =
                new StdlibModuleSource(
                        "sdk",
                        ReadOnlyList.wrap(List.of("gfx")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "gfx.pbs",
                                                """
                                                declare host Gfx {
                                                  [Host(module = "gfx2d", name = "draw_pixel", version = 1)]
                                                  [Capability(name = "gfx2d")]
                                                  fn draw(x: int, y: int) -> void;
                                                }
                                                """))),
                        "pub host Gfx;");
        final var frontendService =
                new PbsFrontendPhaseService(
                        resolverForMajor(7, stdlibModule), new InterfaceModuleLoader(2_000_000));

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        7,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                frontendService.compile(
                        ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_UNRESOLVED
                                                        .name())));
        assertEquals(1, irBackend.getFunctions().size());
        assertEquals("use", irBackend.getFunctions().getFirst().name());
    }

    @Test
    void shouldReportReservedImportModuleNotFoundWhenStdlibResolverMissesModule()
            throws IOException {
        final var projectRoot = tempDir.resolve("project-stdlib-missing");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { draw } from @sdk:gfx;
                fn use() -> int { return 1; }
                """);
        Files.writeString(modBarrel, "pub fn use() -> int;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var frontendService =
                new PbsFrontendPhaseService(
                        resolverForMajor(7), new InterfaceModuleLoader(2_100_000));
        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        7,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                frontendService.compile(
                        ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND
                                                        .name())));
        assertEquals(0, irBackend.getFunctions().size());
    }

    @Test
    void shouldResolveCoreColorImportFromBootstrapStdlib() throws IOException {
        final var projectRoot = tempDir.resolve("project-bootstrap-core-color");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Color } from @core:color;
                declare contract Palette {
                  fn pick(base: Color) -> Color;
                }
                """);
        Files.writeString(modBarrel, "pub contract Palette;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_UNRESOLVED
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_NOT_PUBLIC
                                                        .name())));
        assertEquals(0, irBackend.getFunctions().size());
        assertTrue(
                irBackend.getReservedMetadata().builtinTypeSurfaces().stream()
                        .anyMatch(
                                t -> t.sourceTypeName().equals("Color") && t.fields().size() == 1));
    }

    @Test
    void shouldResolveSdkGfxImportFromBootstrapStdlib() throws IOException {
        final var projectRoot = tempDir.resolve("project-bootstrap-sdk-gfx");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Gfx } from @sdk:gfx;
                declare contract Renderer {
                  fn render(gfx: Gfx) -> void;
                }
                """);
        Files.writeString(modBarrel, "pub contract Renderer;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_UNRESOLVED
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_NOT_PUBLIC
                                                        .name())));
        assertEquals(0, irBackend.getFunctions().size());
        assertTrue(
                irBackend.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowGfx")
                                        && h.sourceMethodName().equals("clear")));
    }

    @Test
    void shouldResolveSdkAssetImportFromBootstrapStdlib() throws IOException {
        final var projectRoot = tempDir.resolve("project-bootstrap-sdk-asset");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Assets } from @sdk:asset;
                declare contract Loader {
                  fn load(assets: Assets) -> void;
                }
                """);
        Files.writeString(modBarrel, "pub contract Loader;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_MODULE_NOT_FOUND
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_UNRESOLVED
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_NOT_PUBLIC
                                                        .name())));
        assertEquals(0, irBackend.getFunctions().size());
        assertTrue(
                irBackend.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowAssets")
                                        && h.sourceMethodName().equals("load")
                                        && h.abiModule().equals("asset")
                                        && Objects.equals(h.assetLoweringParam(), 0)));
    }

    @Test
    void importedGenericOverloadsRetainEveryGeneratedTarget() throws IOException {
        var root = tempDir.resolve("generic-overloads");
        var src = root.resolve("src");
        var a = src.resolve("factory");
        var b = src.resolve("game");
        Files.createDirectories(a);
        Files.createDirectories(b);
        Files.writeString(
                a.resolve("main.pbs"),
                "fn id<T>(value: T, x: int) -> T { return value; } fn id<T>(value: T, x: str) -> T { return value; }");
        Files.writeString(
                a.resolve("mod.barrel"),
                "pub fn id<T>(value: T, x: int) -> T; pub fn id<T>(value: T, x: str) -> T;");
        Files.writeString(
                b.resolve("main.pbs"),
                "import { id as identity } from @app:factory; fn run() -> int { let x = identity<int>(1, 2); return identity<int>(x, \"str\"); } [Frame] fn frame() -> void {}");
        Files.writeString(b.resolve("mod.barrel"), "pub fn run() -> int; pub fn frame() -> void;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(src)))
                                .build());
        for (var dir : List.of(a, b)) {
            registerFile(project, root, dir.resolve("main.pbs"), files);
            registerFile(project, root, dir.resolve("mod.barrel"), files);
        }
        var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        AppMode.Game);
        var diagnostics = DiagnosticSink.empty();
        var backend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertEquals(
                0,
                diagnostics.errorCount(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        var run =
                backend.getExecutableFunctions().stream()
                        .filter(f -> f.callableName().equals("run"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(
                2,
                run.instructions().stream()
                        .filter(i ->
                                i.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.CALL_FUNC)
                        .count());
    }

    @Test
    void importedGenericAliasesCompileAcrossModules() throws IOException {
        var root = tempDir.resolve("generic-alias");
        var src = root.resolve("src");
        var a = src.resolve("factory");
        var b = src.resolve("game");
        Files.createDirectories(a);
        Files.createDirectories(b);
        Files.writeString(
                a.resolve("main.pbs"),
                "declare struct Box<T>(pub mut value: optional T = none); fn id<T>(value: T) -> T { return value; }");
        Files.writeString(
                a.resolve("mod.barrel"), "pub struct Box<T>; pub fn id<T>(value: T) -> T;");
        Files.writeString(
                b.resolve("main.pbs"),
                "import { Box as Container, id as identity } from @app:factory; fn run() -> int { let x = new Container<int>(); return identity<int>(1); } [Frame] fn frame() -> void {}");
        Files.writeString(b.resolve("mod.barrel"), "pub fn run() -> int; pub fn frame() -> void;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(src)))
                                .build());
        for (var dir : List.of(a, b)) {
            registerFile(project, root, dir.resolve("main.pbs"), files);
            registerFile(project, root, dir.resolve("mod.barrel"), files);
        }
        var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        AppMode.Game);
        var diagnostics = DiagnosticSink.empty();
        var backend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertEquals(
                0,
                diagnostics.errorCount(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        var run =
                backend.getExecutableFunctions().stream()
                        .filter(f -> f.callableName().equals("run"))
                        .findFirst()
                        .orElseThrow();
        assertTrue(
                run.instructions().stream()
                        .anyMatch(i ->
                                i.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.CALL_FUNC));
    }

    @Test
    void reexportedFunctionCallsItsDefiningModule() throws IOException {
        var root = tempDir.resolve("reexport-owner");
        var src = root.resolve("src");
        var a = src.resolve("a");
        var b = src.resolve("b");
        var c = src.resolve("c");
        Files.createDirectories(a);
        Files.createDirectories(b);
        Files.createDirectories(c);
        Files.writeString(
                a.resolve("main.pbs"),
                "declare global SCORE: int = 1; declare service Runner { fn value() -> int { return 2; } } fn target() -> int { return 1; }");
        Files.writeString(
                a.resolve("mod.barrel"),
                "pub global SCORE; pub service Runner; pub fn target() -> int;");
        Files.writeString(b.resolve("main.pbs"), "import { SCORE, Runner, target } from @app:a;");
        Files.writeString(
                b.resolve("mod.barrel"),
                "pub global SCORE; pub service Runner; pub fn target() -> int;");
        Files.writeString(
                c.resolve("main.pbs"),
                "import { SCORE, Runner, target } from @app:b; fn caller() -> int { return target() + SCORE + Runner.value(); } [Frame] fn frame() -> void {}");
        Files.writeString(
                c.resolve("mod.barrel"), "pub fn caller() -> int; pub fn frame() -> void;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(src)))
                                .build());
        for (var dir : List.of(a, b, c)) {
            registerFile(project, root, dir.resolve("main.pbs"), files);
            registerFile(project, root, dir.resolve("mod.barrel"), files);
        }
        var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        AppMode.Game);
        var diagnostics = DiagnosticSink.empty();
        var backend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertEquals(
                0,
                diagnostics.errorCount(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        var target =
                backend.getExecutableFunctions().stream()
                        .filter(f -> f.callableName().equals("target"))
                        .findFirst()
                        .orElseThrow();
        var caller =
                backend.getExecutableFunctions().stream()
                        .filter(f -> f.callableName().equals("caller"))
                        .findFirst()
                        .orElseThrow();
        var call =
                caller.instructions().stream()
                        .filter(i ->
                                i.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.CALL_FUNC)
                        .findFirst()
                        .orElseThrow();
        assertEquals(target.moduleId(), call.calleeModuleId());
        var serviceCall =
                caller.instructions().stream()
                        .filter(i ->
                                i.kind()
                                                == p.studio.compiler.models
                                                        .IRBackendExecutableFunction.InstructionKind
                                                        .CALL_FUNC
                                        && target.moduleId().equals(i.calleeModuleId()))
                        .count();
        assertTrue(serviceCall >= 2);
        assertTrue(
                caller.instructions().stream()
                        .anyMatch(i ->
                                i.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.GET_GLOBAL));
    }

    @Test
    void shouldLowerSdkGfxServiceFacadeCallsWithoutHostCallableAmbiguity() throws IOException {
        final var projectRoot = tempDir.resolve("project-bootstrap-sdk-gfx-facade-call");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Color } from @core:color;
                import { Gfx } from @sdk:gfx;

                [Frame]
                fn frame() -> void
                {
                    Gfx.clear(new Color(6577));
                }
                """);
        Files.writeString(modBarrel, "pub fn frame() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors
                                                        .E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE
                                                        .name())));
        assertTrue(
                irBackend.getExecutableFunctions().stream()
                        .anyMatch(function -> "frame".equals(function.callableName())));
    }

    @Test
    void shouldLowerSharedVec2IntrinsicMethods() throws IOException {
        var root = tempDir.resolve("vec2-intrinsics");
        var src = root.resolve("src");
        var module = src.resolve("app");
        Files.createDirectories(module);
        var source = module.resolve("main.pbs");
        var barrel = module.resolve("mod.barrel");
        Files.writeString(
                source,
                """
                import { Vec2 } from @core:math;
                [Frame] fn frame() -> void {
                    let a: Vec2 = new Vec2(3.0, 4.0);
                    let b = new Vec2(1.0, 2.0);
                    a = new Vec2(3.0, 4.0);
                    let d = a.dot(b);
                    let n = a.length();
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
                                .sourceRoots(ReadOnlyList.wrap(List.of(src)))
                                .build());
        for (var path : List.of(source, barrel)) registerFile(project, root, path, files);
        var diagnostics = DiagnosticSink.empty();
        var ir =
                new PbsFrontendPhaseService()
                        .compile(
                                new FrontendPhaseContext(
                                        projects,
                                        files,
                                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                                        1,
                                        AppMode.Game),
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
        var names =
                ir.getExecutableFunctions().stream()
                        .flatMap(fn -> fn.instructions().stream())
                        .filter(ins ->
                                ins.kind()
                                        == IRBackendExecutableFunction.InstructionKind
                                                .CALL_INTRINSIC)
                        .map(ins -> ins.intrinsicCall().canonicalName())
                        .toList();
        assertTrue(names.contains("vec2.dot"), names.toString());
        assertTrue(names.contains("vec2.length"), names.toString());
        var calls =
                ir.getExecutableFunctions().stream()
                        .flatMap(fn -> fn.instructions().stream())
                        .filter(ins ->
                                ins.kind()
                                        == IRBackendExecutableFunction.InstructionKind
                                                .CALL_INTRINSIC)
                        .toList();
        assertTrue(
                calls.stream()
                        .anyMatch(ins ->
                                ins.intrinsicCall().canonicalName().equals("vec2.dot")
                                        && ins.expectedArgSlots() == 4
                                        && ins.expectedRetSlots() == 1));
        assertTrue(
                calls.stream()
                        .anyMatch(ins ->
                                ins.intrinsicCall().canonicalName().equals("vec2.length")
                                        && ins.expectedArgSlots() == 2
                                        && ins.expectedRetSlots() == 1));
    }

    @Test
    void shouldLowerCoreColorConstructorsAndConstantsFromBootstrapStdlib() throws IOException {
        final var projectRoot = tempDir.resolve("project-bootstrap-core-color-rgba");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Color, RED, TRANSPARENT } from @core:color;
                import { Gfx } from @sdk:gfx;

                [Frame]
                fn frame() -> void
                {
                    let tint: Color = Color.rgba(1, 2, 3, 128);
                    let web: Color = Color.html_rgba("#11223344");
                    Gfx.clear(RED);
                    Gfx.fill_rect(0, 0, 1, 1, tint);
                    Gfx.fill_rect(1, 0, 1, 1, web);
                    Gfx.fill_rect(2, 0, 1, 1, TRANSPARENT);
                }
                """);
        Files.writeString(modBarrel, "pub fn frame() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertFalse(
                diagnostics.hasErrors(),
                "diagnostics="
                        + diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList());
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors
                                                        .E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE
                                                        .name())),
                "diagnostics="
                        + diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList());
        final var intrinsicNames =
                irBackend.getExecutableFunctions().stream()
                        .flatMap(function -> function.instructions().stream())
                        .filter(instruction ->
                                instruction.kind()
                                        == IRBackendExecutableFunction.InstructionKind
                                                .CALL_INTRINSIC)
                        .map(instruction -> instruction.intrinsicCall().canonicalName())
                        .toList();
        assertTrue(intrinsicNames.contains("color.rgba"), "intrinsics=" + intrinsicNames);
        assertTrue(intrinsicNames.contains("color.html_rgba"), "intrinsics=" + intrinsicNames);
        assertTrue(
                irBackend.getExecutableFunctions().stream()
                        .flatMap(f -> f.instructions().stream())
                        .anyMatch(i ->
                                i.kind()
                                                == IRBackendExecutableFunction.InstructionKind
                                                        .BUILTIN_CONST
                                        && i.label().equals("color.red@1")));
        assertTrue(
                irBackend.getExecutableFunctions().stream()
                        .flatMap(f -> f.instructions().stream())
                        .anyMatch(i ->
                                i.kind()
                                                == IRBackendExecutableFunction.InstructionKind
                                                        .BUILTIN_CONST
                                        && i.label().equals("color.transparent@1")));
    }

    @Test
    void nativeSceneOptInCompilesTransformMethods() throws IOException {
        final var root = tempDir.resolve("native-scene-opt-in");
        final var sourceRoot = root.resolve("src");
        final var module = sourceRoot.resolve("app");
        Files.createDirectories(module);
        final var source = module.resolve("source.pbs");
        final var barrel = module.resolve("mod.barrel");
        Files.writeString(
                source,
                """
                import { NativeScene } from @core:scene/native;
                import { Transform2D } from @core:scene/arena;
                import { Camera2D } from @core:scene/arena;
                import { Vec2 } from @core:math;
                fn move(original: Transform2D) {
                    let alias = original;
                    alias.position_write(new Vec2(3.0, 4.0));
                    let value = original.position_read();
                }
                fn change_camera(camera: Camera2D) -> bool { return camera.set_priority(20); }
                [Frame] fn frame() -> void {}
                """);
        Files.writeString(barrel, "pub fn frame() -> void;");
        final var projects = new ProjectTable();
        final var files = new FileTable(1);
        final var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());
        registerFile(project, root, source, files);
        registerFile(project, root, barrel, files);
        final var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();
        final var ir =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        assertTrue(
                ir.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h -> h.abiModule().equals("scene_arena")));
    }

    @Test
    void nativeTransformInternalOperationsAndBackingConstructorAreNotPublic() throws IOException {
        final var root = tempDir.resolve("native-scene-private");
        final var sourceRoot = root.resolve("src");
        final var module = sourceRoot.resolve("app");
        Files.createDirectories(module);
        final var source = module.resolve("source.pbs");
        final var barrel = module.resolve("mod.barrel");
        Files.writeString(
                source,
                """
                import { NativeScene } from @core:scene/native;
                import { GameObject, Transform2D, Arena as ArenaAlias, SpriteRenderer as RendererAlias, LiveBehaviour as SlotAlias } from @core:scene/arena;
                import { LiveScene as LiveAlias } from @core:scene;
                import { Vec2 } from @core:math;
                import { Scene } from @sdk:scene;
                declare struct LiveScene() {
                    fn attack_alias(live: LiveAlias) { live.__boundary_reserved(); }
                }
                declare struct LoadingUI() { fn attack(live: LiveAlias) { live.__loading_should_stop(); } }
                fn attackObject(object: GameObject) {
                    let alias = new GameObject.make(object.definition, none, object.transform);
                }
                fn attack(live: LiveAlias) {
                    live.__boundary_reserved();
                    let hiddenSceneBusy = live.nativeBusy;
                    live.nativeBusy = false;
                }
                fn attackSlot(slot: SlotAlias) {
                    let hiddenPainter = slot.nativePainter;
                    slot.nativePainter = none;
                    let forgedSlot = new SlotAlias("", none, none, none, none, none, none, none, none,
                        false, false, 0, false, false, 0, false, false, false, none);
                }
                fn attackRenderer(renderer: RendererAlias) {
                    let hidden = renderer.nativeRef;
                }
                fn attackTransform(transform: Transform2D) {
                    transform.__retire_resident();
                    let hidden = transform.__dynamic_native();
                    let invalid = new Transform2D(Scene.open().arena, none, none, false);
                    let forged = new ArenaAlias("", none, none, 0, none, none, none, none, none,
                        none, none, false, false, 0 as long, some(Scene.open().arena), new array<Transform2D>(0));
                    let hiddenBacking = forged.nativeOwners;
                    forged.nativeOwners = new array<GameObject>(0);
                    let hiddenBusy = forged.nativeBusy;
                    forged.nativeBusy = false;
                    forged.__snapshot_activation();
                    let hiddenCleanup = forged.__cleanup_reserved();
                    let hiddenHeld = forged.__cleanup_held();
                    forged.__cleanup_release();
                    let hiddenBusyCheck = forged.__is_busy();
                    let hiddenReference = transform.nativePosition;
                    transform.nativePosition = Scene.open().arena;
                }
                [Frame] fn frame() -> void {}
                """);
        Files.writeString(barrel, "pub fn frame() -> void;");
        final var projects = new ProjectTable();
        final var files = new FileTable(1);
        final var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());
        registerFile(project, root, source, files);
        registerFile(project, root, barrel, files);
        final var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();
        new PbsFrontendPhaseService()
                .compile(ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertTrue(
                diagnostics.errorCount() >= 10,
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        assertTrue(
                diagnostics.stream()
                                .filter(d -> d.getCode().equals("E_SEM_STRUCT_CONSTRUCTION_ARITY"))
                                .count()
                        >= 1);
        assertTrue(
                diagnostics.stream()
                                .filter(d -> d.getCode().equals("E_SEM_SDK_PRIVATE_MEMBER"))
                                .count()
                        >= 8);
        assertTrue(
                diagnostics.stream()
                                .filter(d -> d.getCode().equals("E_SEM_FIELD_READ_ACCESS_DENIED"))
                                .count()
                        >= 5);
        assertTrue(
                diagnostics.stream()
                                .filter(d -> d.getCode().equals("E_SEM_FIELD_WRITE_ACCESS_DENIED"))
                                .count()
                        >= 5);
        var text = Files.readString(source);
        for (var expected :
                Map.of(
                                "live.__loading_should_stop();", "E_SEM_SDK_PRIVATE_MEMBER",
                                "forged.__snapshot_activation();", "E_SEM_SDK_PRIVATE_MEMBER",
                                "let hiddenBacking = forged.nativeOwners;",
                                        "E_SEM_FIELD_READ_ACCESS_DENIED",
                                "forged.nativeOwners = new array<GameObject>(0);",
                                        "E_SEM_FIELD_WRITE_ACCESS_DENIED",
                                "let hiddenPainter = slot.nativePainter;",
                                        "E_SEM_FIELD_READ_ACCESS_DENIED",
                                "slot.nativePainter = none;", "E_SEM_FIELD_WRITE_ACCESS_DENIED")
                        .entrySet()) {
            int start = text.indexOf(expected.getKey());
            int end = start + expected.getKey().length();
            assertTrue(
                    diagnostics.stream()
                            .anyMatch(d ->
                                    d.getCode().equals(expected.getValue())
                                            && d.getSpan().getStart() >= start
                                            && d.getSpan().getStart() < end),
                    () ->
                            expected
                                    + " not reported at source line: "
                                    + diagnostics.stream().map(Object::toString).toList());
        }
    }

    @Test
    void unusedSourceCannotEnableNativeSceneForRootLifecycle() throws IOException {
        final var root = tempDir.resolve("native-scene-unused");
        final var sourceRoot = root.resolve("src");
        final var module = sourceRoot.resolve("app");
        final var unused = sourceRoot.resolve("unused");
        Files.createDirectories(module);
        Files.createDirectories(unused);
        final var source = module.resolve("source.pbs");
        final var barrel = module.resolve("mod.barrel");
        final var other = unused.resolve("source.pbs");
        final var otherBarrel = unused.resolve("mod.barrel");
        Files.writeString(
                source,
                """
                import { Transform2D } from @core:scene/arena;
                import { Vec2 } from @core:math;
                fn move(transform: Transform2D) { transform.position_write(new Vec2(3.0, 4.0)); }
                [Frame] fn frame() -> void {}
                """);
        Files.writeString(barrel, "pub fn frame() -> void;");
        Files.writeString(
                other, "import { NativeScene } from @core:scene/native;\nfn unused() -> void {}\n");
        Files.writeString(otherBarrel, "pub fn unused() -> void;");
        final var projects = new ProjectTable();
        final var files = new FileTable(1);
        final var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());
        for (var file : List.of(source, barrel, other, otherBarrel))
            registerFile(project, root, file, files);
        final var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();
        final var ir =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        var withUnusedImport =
                ir.getReservedMetadata().hostMethodBindings().stream()
                        .filter(h -> h.abiModule().equals("scene_arena"))
                        .map(h -> h.abiMethod())
                        .collect(Collectors.toSet());
        assertFalse(withUnusedImport.isEmpty());
        Files.writeString(other, "fn unused() -> void {}\n");
        final var secondDiagnostics = DiagnosticSink.empty();
        final var withoutImport =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx,
                                secondDiagnostics,
                                LogAggregator.empty(),
                                BuildingIssueSink.empty());
        assertFalse(secondDiagnostics.hasErrors());
        assertEquals(
                withUnusedImport,
                withoutImport.getReservedMetadata().hostMethodBindings().stream()
                        .filter(h -> h.abiModule().equals("scene_arena"))
                        .map(h -> h.abiMethod())
                        .collect(Collectors.toSet()));
    }

    @Test
    void generatedScenePlaySelectsNativeOnlyForExplicitBuildContext() throws IOException {
        for (int mode : List.of(0, 1, 2)) {
            final var root = tempDir.resolve("generated-native-" + mode);
            final var module = root.resolve("src/app");
            Files.createDirectories(module);
            final var source = module.resolve("source.pbs");
            final var barrel = module.resolve("mod.barrel");
            Files.writeString(
                    source,
                    """
                    import { GameObject, Behaviour, Camera2D } from @core:scene/arena;
                    import { Updatable } from @core:scene;
                    import { Vec2 } from @core:math;
                    [Behaviour(name="CameraProbe")] rom CameraProbeDef { [BehaviourRef(target="Camera2D")] camera: int; }
                    declare struct CameraProbe with Behaviour(pub owner: GameObject, pub mut camera: optional Camera2D, pub mut ticks: int) {
                        ctor attach(owner: GameObject, settings: CameraProbeDef) { this.owner = owner; this.camera = none; this.ticks = 0; }
                    }
                    implements Updatable for CameraProbe using probe {
                        fn on_update() {
                            probe.owner.transform.position_write(new Vec2(32.5, -15.5));
                            probe.ticks += 1;
                            if let camera = probe.camera {
                                if probe.ticks == 10 { if camera.set_priority(101) { probe.owner.set_active(false); } }
                                if probe.ticks == 11 { if camera.set_priority(-1) { probe.owner.set_active(false); } }
                                if probe.ticks == 20 { let _changed = camera.set_priority(10); }
                                if probe.ticks == 40 { let _changed = camera.set_priority(50); }
                            }
                            if probe.ticks == 80 { probe.owner.set_active(false); }
                        }
                    }
                    [Behaviour(name="BackupProbe")] rom BackupProbeDef {}
                    declare struct BackupProbe with Behaviour(pub owner: GameObject, pub mut ticks: int) {
                        ctor attach(owner: GameObject, settings: BackupProbeDef) { this.owner = owner; this.ticks = 0; }
                    }
                    implements Updatable for BackupProbe using probe {
                        fn on_update() { probe.ticks += 1; if probe.ticks == 100 { probe.owner.set_active(false); } }
                    }
                    """
                            + (mode == 2
                                    ? "[Frame] fn frame() -> void {}\n"
                                    : "fn helper() -> void {}\n"));
            Files.writeString(
                    barrel,
                    "pub rom CameraProbeDef; pub struct CameraProbe; pub rom BackupProbeDef; pub struct BackupProbe; "
                            + (mode == 2 ? "pub fn frame() -> void;" : "pub fn helper() -> void;"));
            final var projects = new ProjectTable();
            final var files = new FileTable(1);
            final var project =
                    projects.register(
                            ProjectDescriptor.builder()
                                    .rootPath(root)
                                    .name("app")
                                    .version("1.0.0")
                                    .sourceRoots(ReadOnlyList.wrap(List.of(root.resolve("src"))))
                                    .build());
            registerFile(project, root, source, files);
            registerFile(project, root, barrel, files);
            var composition = new ScenePlayComposition(List.of());
            var assets =
                    ReadOnlyList.wrap(
                            List.of(
                                    new Addressable(
                                            "assets.generated.scenePlay",
                                            1,
                                            "ScenePlayDef",
                                            Map.of(
                                                    "initial",
                                                    List.of(
                                                            new FESurfaceContext.AssetTarget(
                                                                    5, true, "SceneDef"),
                                                            new FESurfaceContext.AssetTarget(
                                                                    9, true, "SceneDef")))),
                                    new Addressable(
                                            "assets.generated.cameraConfig",
                                            2,
                                            "Camera2DDef",
                                            Map.of("priority", 50)),
                                    new Addressable(
                                            "assets.generated.cameraPosition",
                                            3,
                                            "Vec2Def",
                                            Map.of("x", 0, "y", 0)),
                                    new Addressable(
                                            "assets.generated.cameraObject",
                                            4,
                                            "GameObjectDef",
                                            Map.of(
                                                    "id",
                                                    "camera",
                                                    "name",
                                                    "Camera",
                                                    "parent",
                                                    0,
                                                    "behaviours",
                                                    Map.of("Camera2D", 0),
                                                    "configs",
                                                    Map.of(
                                                            "Camera2DDef",
                                                            new FESurfaceContext.AssetTarget(
                                                                    2, true, "Camera2DDef")),
                                                    "behaviourCount",
                                                    1,
                                                    "localPosition",
                                                    new FESurfaceContext.AssetTarget(
                                                            3, true, "Vec2Def"))),
                                    new Addressable(
                                            "assets.generated.cameraScene",
                                            5,
                                            "SceneDef",
                                            Map.of(
                                                    "name",
                                                    "Camera test",
                                                    "objects",
                                                    List.of(
                                                            new FESurfaceContext.AssetTarget(
                                                                    10, true, "GameObjectDef"),
                                                            new FESurfaceContext.AssetTarget(
                                                                    4, true, "GameObjectDef")),
                                                    "slots",
                                                    Map.of("rig", 0, "camera", 1),
                                                    "autoEnter",
                                                    1,
                                                    "banks",
                                                    List.of(),
                                                    "tilemaps",
                                                    List.of(),
                                                    "ui",
                                                    List.of())),
                                    new Addressable(
                                            "assets.generated.cameraProbe",
                                            6,
                                            "CameraProbeDef",
                                            Map.of("camera", 1)),
                                    new Addressable(
                                            "assets.generated.backupObject",
                                            7,
                                            "GameObjectDef",
                                            Map.of(
                                                    "id",
                                                    "backup",
                                                    "name",
                                                    "Backup",
                                                    "parent",
                                                    -1,
                                                    "behaviours",
                                                    Map.of("Camera2D", 0, "BackupProbe", 1),
                                                    "configs",
                                                    Map.of(
                                                            "Camera2DDef",
                                                            new FESurfaceContext.AssetTarget(
                                                                    8, true, "Camera2DDef"),
                                                            "BackupProbeDef",
                                                            new FESurfaceContext.AssetTarget(
                                                                    12, true, "BackupProbeDef")),
                                                    "behaviourCount",
                                                    2,
                                                    "localPosition",
                                                    new FESurfaceContext.AssetTarget(
                                                            11, true, "Vec2Def"))),
                                    new Addressable(
                                            "assets.generated.backupConfig",
                                            8,
                                            "Camera2DDef",
                                            Map.of("priority", 20)),
                                    new Addressable(
                                            "assets.generated.backupScene",
                                            9,
                                            "SceneDef",
                                            Map.of(
                                                    "name",
                                                    "Backup scene",
                                                    "objects",
                                                    List.of(
                                                            new FESurfaceContext.AssetTarget(
                                                                    7, true, "GameObjectDef")),
                                                    "slots",
                                                    Map.of("backup", 0),
                                                    "autoEnter",
                                                    1,
                                                    "banks",
                                                    List.of(),
                                                    "tilemaps",
                                                    List.of(),
                                                    "ui",
                                                    List.of())),
                                    new Addressable(
                                            "assets.generated.cameraRig",
                                            10,
                                            "GameObjectDef",
                                            Map.of(
                                                    "id",
                                                    "rig",
                                                    "name",
                                                    "Rig",
                                                    "parent",
                                                    -1,
                                                    "behaviours",
                                                    Map.of("CameraProbe", 0),
                                                    "configs",
                                                    Map.of(
                                                            "CameraProbeDef",
                                                            new FESurfaceContext.AssetTarget(
                                                                    6, true, "CameraProbeDef")),
                                                    "behaviourCount",
                                                    1,
                                                    "localPosition",
                                                    new FESurfaceContext.AssetTarget(
                                                            3, true, "Vec2Def"))),
                                    new Addressable(
                                            "assets.generated.backupPosition",
                                            11,
                                            "Vec2Def",
                                            Map.of("x", 70, "y", 40)),
                                    new Addressable(
                                            "assets.generated.backupProbe",
                                            12,
                                            "BackupProbeDef",
                                            Map.of())));
            var bankId = UUID.fromString("12345678-1234-1234-1234-123456789abc");
            var fingerprint = "a".repeat(64);
            var animation =
                    new AnimationSource(
                            "app",
                            root,
                            root.resolve("animation.json"),
                            fingerprint,
                            new AnimationDocument(
                                    1,
                                    bankId.toString(),
                                    List.of(new AnimationDocument.Binding("idle", 1, fingerprint)),
                                    List.of(
                                            new AnimationDocument.Animator(
                                                    "hero",
                                                    "idle",
                                                    List.of(
                                                            new AnimationDocument.Clip(
                                                                    "idle",
                                                                    "once",
                                                                    List.of(
                                                                            new AnimationDocument
                                                                                    .Frame(
                                                                                    "idle",
                                                                                    1))))))),
                            new GlyphBankLayout(
                                    bankId,
                                    fingerprint,
                                    root,
                                    List.of(
                                            new GlyphBankLayout.Glyph(
                                                    "idle", 1, fingerprint, null))));
            var surface =
                    new FESurfaceContext(
                            assets, ReadOnlyList.from(animation), Map.of(), composition);
            if (mode != 0) surface = surface.withExperimentalNativeScene();
            final var ctx =
                    new FrontendPhaseContext(
                            projects,
                            files,
                            new BuildStack(ReadOnlyList.wrap(List.of(project))),
                            1,
                            AppMode.Game,
                            HostAdmissionContext.permissiveDefault(),
                            surface);
            final var diagnostics = DiagnosticSink.empty();
            final var ir =
                    new PbsFrontendPhaseService()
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
            assertTrue(
                    ir.getReservedMetadata().hostMethodBindings().stream()
                            .anyMatch(h -> h.abiModule().equals("scene_arena")),
                    "Core scene ABI must be present in mode " + mode);
            assertTrue(
                    ir.getReservedMetadata().hostMethodBindings().stream()
                            .anyMatch(h ->
                                    h.abiModule().equals("camera_queue")
                                            && h.abiMethod().equals("register")),
                    "Camera queue ABI must be present in mode " + mode);
            if (mode == 1 && System.getenv("PROMETEU_CAMERA_IR") != null) {
                var codec = new IRBackendProtobufCodec();
                var assembled =
                        new LifecycleAssemblerService().assemble(ir, BuildingIssueSink.empty());
                Files.write(
                        Path.of(System.getenv("PROMETEU_CAMERA_IR")),
                        codec.encode(assembled, "core-v1"));
            }
            var captured = ConsumedSources.capture(files, 1_000_000, 1024, 16_000_000);
            var generated =
                    captured.stream()
                            .filter(item -> item.kind().equals("generated"))
                            .collect(
                                    Collectors.toMap(
                                            item -> Path.of(item.logicalPath()),
                                            item -> item.text()));
            var animationModule =
                    Path.of("@generated/animations/b_12345678123412341234123456789abc");
            assertEquals(
                    Set.of(
                            Path.of("@generated/play/bootstrap.pbs"),
                            Path.of("@generated/play/mod.barrel"),
                            animationModule.resolve("main.pbs"),
                            animationModule.resolve("mod.barrel")),
                    generated.keySet());
            assertTrue(generated.get(animationModule.resolve("main.pbs")).contains("create_hero"));
        }
    }

    @Test
    void shouldCompileSdkSceneReferenceFromInstalledModule() throws IOException {
        final var root = tempDir.resolve("scene-sdk");
        final var sourceRoot = root.resolve("src");
        final var module = sourceRoot.resolve("app");
        Files.createDirectories(module);
        final var source = module.resolve("source.pbs");
        final var barrel = module.resolve("mod.barrel");
        Files.writeString(
                source,
                """
                import { Scene, SceneRef } from @sdk:scene;
                [Frame] fn frame() -> void {
                    let opened = Scene.open();
                    let created = Scene.entity_create_root(opened.arena, 0, 1.0, 2.0);
                    let aliases: array<SceneRef> = new array(1);
                    aliases[0] = created.entity;
                    let alias = aliases[0] else created.entity;
                    Scene.position_set(alias, 5.0, 6.0);
                    let value = Scene.position_read(alias);
                    let renderer = Scene.renderer_create(alias, 0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0, 0);
                    Scene.sprite_set(renderer.renderer, true, 1, 2, 3, 4, 5, 0.0, 0.0, 0.0, 0.0, false, false);
                    let visual = Scene.sprite_read(renderer.renderer);
                    let selection = Scene.query_sprites(opened.arena);
                    let count = Scene.count_sprites(selection.selection, 3);
                    Scene.result_release(selection.selection);
                    Scene.close(opened.arena);
                }
                """);
        Files.writeString(barrel, "pub fn frame() -> void;");
        final var projects = new ProjectTable();
        final var files = new FileTable(1);
        final var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());
        registerFile(project, root, source, files);
        registerFile(project, root, barrel, files);
        final var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();
        final var ir =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        assertTrue(
                ir.getRegistry().types().stream()
                        .anyMatch(type ->
                                type.body() instanceof Builtin builtin && builtin.id() == 0x1C));
    }

    @Test
    void shouldRejectConstructionOfSdkSceneReference() throws IOException {
        final var root = tempDir.resolve("scene-forgery");
        final var sourceRoot = root.resolve("src");
        final var module = sourceRoot.resolve("app");
        Files.createDirectories(module);
        final var source = module.resolve("source.pbs");
        final var barrel = module.resolve("mod.barrel");
        Files.writeString(
                source,
                "import { Scene, SceneRef } from @sdk:scene; declare contract Listener { fn run() -> void; } [Frame] fn frame() -> void { let forged = new SceneRef(); let opened = Scene.open(); let bad = opened.arena as Listener; }");
        Files.writeString(barrel, "pub fn frame() -> void;");
        final var projects = new ProjectTable();
        final var files = new FileTable(1);
        final var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());
        registerFile(project, root, source, files);
        registerFile(project, root, barrel, files);
        final var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();
        new PbsFrontendPhaseService()
                .compile(ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertTrue(
                diagnostics.stream()
                        .anyMatch(d -> d.getCode().equals("E_SEM_OPAQUE_BUILTIN_CONSTRUCTION")),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        assertTrue(
                diagnostics.stream()
                        .anyMatch(d -> d.getCode().equals("E_SEM_OPAQUE_BUILTIN_TYPE_MISMATCH")),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
    }

    @Test
    void shouldLowerSdkComposerEmitSpriteFacadeUsingCanonicalComposerContract() throws IOException {
        final var projectRoot = tempDir.resolve("project-bootstrap-sdk-composer-emit-sprite");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Composer } from @sdk:composer;
                import { Color } from @core:color;

                fn render() -> int
                {
                    Composer.set_background(Color.rgba(1, 2, 3, 255));
                    Composer.emit_screen_sprite(7, 3, 12, 18, 0, 2, false, true, 1);
                    Composer.emit_world_sprite(7, 3, 12, 18, 0, 2, false, true, 1);
                    return Composer.emit_hud_glyph(2, 7, 3, 12, 18);
                }

                [Frame]
                fn frame() -> void
                {
                    render();
                    return;
                }
                """);
        Files.writeString(
                modBarrel,
                """
                pub fn render() -> int;
                pub fn frame() -> void;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors
                                                        .E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE
                                                        .name())));
        assertTrue(
                irBackend.getExecutableFunctions().stream()
                        .anyMatch(function -> "frame".equals(function.callableName())));
        assertTrue(
                irBackend.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowComposer")
                                        && h.sourceMethodName().equals("emit_screen_sprite")
                                        && h.abiModule().equals("composer")
                                        && h.abiMethod().equals("emit_screen_sprite")));
        assertTrue(
                irBackend.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowComposer")
                                        && h.sourceMethodName().equals("emit_world_sprite")
                                        && h.abiModule().equals("composer")
                                        && h.abiMethod().equals("emit_world_sprite")));
        assertTrue(
                irBackend.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowComposer")
                                        && h.sourceMethodName().equals("emit_hud_glyph")
                                        && h.abiModule().equals("composer")
                                        && h.abiMethod().equals("emit_hud_glyph")
                                        && h.abiVersion() == 1));
        assertTrue(
                irBackend.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowComposer")
                                        && h.abiModule().equals("composer")
                                        && h.abiMethod().equals("set_background")
                                        && h.abiVersion() == 1));
    }

    @Test
    void shouldLowerSdkComposerSceneBindingFacadesUsingCanonicalComposerContract()
            throws IOException {
        final var projectRoot = tempDir.resolve("project-bootstrap-sdk-composer-scene-binding");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Composer } from @sdk:composer;

                fn bind_tilemap_bank_now() -> long
                {
                    return Composer.reserve_tilemap(0, 4, 0, 0);
                }

                fn unbind_tilemap_bank_now() -> int
                {
                    return Composer.release_tilemap(bind_tilemap_bank_now());
                }

                [Frame]
                fn frame() -> void
                {
                    bind_tilemap_bank_now();
                    unbind_tilemap_bank_now();
                    return;
                }
                """);
        Files.writeString(
                modBarrel,
                """
                pub fn bind_tilemap_bank_now() -> long;
                pub fn unbind_tilemap_bank_now() -> int;
                pub fn frame() -> void;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertFalse(
                diagnostics.hasErrors(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors
                                                        .E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE
                                                        .name())));
        assertTrue(
                irBackend.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowComposer")
                                        && h.sourceMethodName().equals("reserve_tilemap")
                                        && h.abiModule().equals("composer")
                                        && h.abiMethod().equals("reserve_tilemap")));
        assertTrue(
                irBackend.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowComposer")
                                        && h.sourceMethodName().equals("release_tilemap")
                                        && h.abiModule().equals("composer")
                                        && h.abiMethod().equals("release_tilemap")));
    }

    @Test
    void shouldRejectLegacyGfxSetSpriteAfterComposerMigration() throws IOException {
        final var projectRoot = tempDir.resolve("project-bootstrap-sdk-gfx-set-sprite-removed");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Gfx } from @sdk:gfx;

                fn render() -> int
                {
                    return Gfx.set_sprite(2, 0, 12, 18, 7, 3, true, false, true, 1);
                }

                [Frame]
                fn frame() -> void
                {
                    render();
                    return;
                }
                """);
        Files.writeString(
                modBarrel,
                """
                pub fn render() -> int;
                pub fn frame() -> void;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                                .equals(
                                                        PbsSemanticsErrors
                                                                .E_SEM_INVALID_MEMBER_ACCESS
                                                                .name())
                                        || d.getCode()
                                                .equals(
                                                        PbsSemanticsErrors
                                                                .E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE
                                                                .name())));
        assertFalse(
                irBackend.getReservedMetadata().hostMethodBindings().stream()
                        .anyMatch(h ->
                                h.ownerName().equals("LowGfx")
                                        && h.sourceMethodName().equals("set_sprite")));
    }

    @Test
    void shouldReportInconsistentBarrelInsideSdkBootstrapFixture() throws IOException {
        final var projectRoot = tempDir.resolve("project-stdlib-barrel-inconsistent");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Gfx } from @sdk:gfx;
                fn run() -> int { return 1; }
                """);
        Files.writeString(modBarrel, "pub fn run() -> int;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var inconsistentGfxModule =
                new StdlibModuleSource(
                        "sdk",
                        ReadOnlyList.wrap(List.of("gfx")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "main.pbs",
                                                """
                                                declare host Gfx {
                                                  [Host(module = "gfx2d", name = "draw_pixel", version = 1)]
                                                  [Capability(name = "gfx2d")]
                                                  fn draw_pixel(x: int, y: int) -> void;
                                                }
                                                """))),
                        "pub host Missing;");
        final var frontendService =
                new PbsFrontendPhaseService(
                        resolverForMajor(1, inconsistentGfxModule),
                        new InterfaceModuleLoader(2_500_000));
        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                frontendService.compile(
                        ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_UNRESOLVED_BARREL_ENTRY
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_IMPORT_SYMBOL_NOT_PUBLIC
                                                        .name())));
        assertEquals(0, irBackend.getFunctions().size());
    }

    @Test
    void shouldEmitStaticSemanticsErrorForInvalidStdlibBuiltinLayoutShape() throws IOException {
        final var projectRoot = tempDir.resolve("project-stdlib-invalid-metadata");
        final var sourceRoot = projectRoot.resolve("src");
        final var modulePath = sourceRoot.resolve("app");
        Files.createDirectories(modulePath);

        final var sourceFile = modulePath.resolve("source.pbs");
        final var modBarrel = modulePath.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Color } from @core:color;
                fn run() -> int { return 1; }
                """);
        Files.writeString(modBarrel, "pub fn run() -> int;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var invalidColorModule =
                new StdlibModuleSource(
                        "core",
                        ReadOnlyList.wrap(List.of("color")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "main.pbs",
                                                """
                                                declare struct RGBA(raw: int);
                                                [BuiltinType(name = "Color", version = 1)]
                                                declare builtin type Color(
                                                  pub raw: RGBA
                                                ) {
                                                }
                                                """))),
                        "pub struct Color;");
        final var frontendService =
                new PbsFrontendPhaseService(
                        resolverForMajor(1, invalidColorModule),
                        new InterfaceModuleLoader(2_700_000));
        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                frontendService.compile(
                        ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        final var semanticsDiagnostic =
                diagnostics.stream()
                        .filter(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors
                                                        .E_SEM_BUILTIN_LAYOUT_FIELD_TYPE_NOT_ADMISSIBLE
                                                        .name()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(DiagnosticPhase.STATIC_SEMANTICS, semanticsDiagnostic.getPhase());
        assertEquals(semanticsDiagnostic.getCode(), semanticsDiagnostic.getTemplateId());
        assertEquals(0, irBackend.getFunctions().size());
    }

    @Test
    void shouldBlockDependentModulesTransitivelyWhenUpstreamModuleFailsLinking()
            throws IOException {
        final var projectRoot = tempDir.resolve("project-fail-fast-linking");
        final var sourceRoot = projectRoot.resolve("src");
        final var moduleAPath = sourceRoot.resolve("a");
        final var moduleBPath = sourceRoot.resolve("b");
        final var moduleCPath = sourceRoot.resolve("c");
        final var moduleDPath = sourceRoot.resolve("d");
        Files.createDirectories(moduleAPath);
        Files.createDirectories(moduleBPath);
        Files.createDirectories(moduleCPath);
        Files.createDirectories(moduleDPath);

        final var aSource = moduleAPath.resolve("source.pbs");
        final var aBarrel = moduleAPath.resolve("mod.barrel");
        final var aInvalidBarrel = moduleAPath.resolve("extra.barrel");
        Files.writeString(aSource, "fn a_entry() -> int { return 1; }");
        Files.writeString(aBarrel, "pub fn a_entry() -> int;");
        Files.writeString(aInvalidBarrel, "pub fn a_entry() -> int;");

        final var bSource = moduleBPath.resolve("source.pbs");
        final var bBarrel = moduleBPath.resolve("mod.barrel");
        Files.writeString(
                bSource,
                """
                import { a_entry } from @app:a;
                fn b_entry() -> int { return 2; }
                """);
        Files.writeString(bBarrel, "pub fn b_entry() -> int;");

        final var cSource = moduleCPath.resolve("source.pbs");
        final var cBarrel = moduleCPath.resolve("mod.barrel");
        Files.writeString(
                cSource,
                """
                import { b_entry } from @app:b;
                fn c_entry() -> int { return 3; }
                """);
        Files.writeString(cBarrel, "pub fn c_entry() -> int;");

        final var dSource = moduleDPath.resolve("source.pbs");
        final var dBarrel = moduleDPath.resolve("mod.barrel");
        Files.writeString(dSource, "fn d_entry() -> int { return 4; }");
        Files.writeString(dBarrel, "pub fn d_entry() -> int;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, aSource, fileTable);
        registerFile(projectId, projectRoot, aBarrel, fileTable);
        registerFile(projectId, projectRoot, aInvalidBarrel, fileTable);
        registerFile(projectId, projectRoot, bSource, fileTable);
        registerFile(projectId, projectRoot, bBarrel, fileTable);
        registerFile(projectId, projectRoot, cSource, fileTable);
        registerFile(projectId, projectRoot, cBarrel, fileTable);
        registerFile(projectId, projectRoot, dSource, fileTable);
        registerFile(projectId, projectRoot, dBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsLinkErrors.E_LINK_INVALID_BARREL_FILENAME
                                                        .name())));
        assertEquals(1, irBackend.getFunctions().size());
        assertEquals("d_entry", irBackend.getFunctions().getFirst().name());
    }

    @Test
    void unresolvedTypeBlocksModuleAndDependentsButNotIndependentModule() throws IOException {
        var root = tempDir.resolve("nominal-block");
        var src = root.resolve("src");
        var a = src.resolve("a");
        var b = src.resolve("b");
        var c = src.resolve("c");
        Files.createDirectories(a);
        Files.createDirectories(b);
        Files.createDirectories(c);
        Files.writeString(a.resolve("main.pbs"), "fn broken(x: Missing) -> int { return 1; }");
        Files.writeString(a.resolve("mod.barrel"), "pub fn broken(x: Missing) -> int;");
        Files.writeString(
                b.resolve("main.pbs"),
                "import { broken } from @app:a; fn dependent() -> int { return 2; }");
        Files.writeString(b.resolve("mod.barrel"), "pub fn dependent() -> int;");
        Files.writeString(c.resolve("main.pbs"), "fn independent() -> int { return 3; }");
        Files.writeString(c.resolve("mod.barrel"), "pub fn independent() -> int;");
        var projects = new ProjectTable();
        var files = new FileTable(1);
        var project =
                projects.register(
                        ProjectDescriptor.builder()
                                .rootPath(root)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(src)))
                                .build());
        for (var dir : List.of(a, b, c)) {
            registerFile(project, root, dir.resolve("main.pbs"), files);
            registerFile(project, root, dir.resolve("mod.barrel"), files);
        }
        var ctx =
                new FrontendPhaseContext(
                        projects,
                        files,
                        new BuildStack(ReadOnlyList.wrap(List.of(project))),
                        AppMode.Game);
        var diagnostics = DiagnosticSink.empty();
        var backend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());
        assertTrue(diagnostics.stream().anyMatch(d -> d.getCode().equals("E_SEM_UNRESOLVED_TYPE")));
        assertEquals(
                List.of("independent"),
                backend.getFunctions().stream().map(f -> f.name()).toList());
    }

    @Test
    void shouldBlockDependentModulesWhenUpstreamModuleFailsHostAdmission() throws IOException {
        final var projectRoot = tempDir.resolve("project-fail-fast-host-admission");
        final var sourceRoot = projectRoot.resolve("src");
        final var dependentModulePath = sourceRoot.resolve("dependent");
        final var independentModulePath = sourceRoot.resolve("independent");
        Files.createDirectories(dependentModulePath);
        Files.createDirectories(independentModulePath);

        final var dependentSource = dependentModulePath.resolve("source.pbs");
        final var dependentBarrel = dependentModulePath.resolve("mod.barrel");
        Files.writeString(
                dependentSource,
                """
                import { Gfx } from @sdk:gfx;
                fn dependent() -> int { return 2; }
                """);
        Files.writeString(dependentBarrel, "pub fn dependent() -> int;");

        final var independentSource = independentModulePath.resolve("source.pbs");
        final var independentBarrel = independentModulePath.resolve("mod.barrel");
        Files.writeString(independentSource, "fn independent() -> int { return 3; }");
        Files.writeString(independentBarrel, "pub fn independent() -> int;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, dependentSource, fileTable);
        registerFile(projectId, projectRoot, dependentBarrel, fileTable);
        registerFile(projectId, projectRoot, independentSource, fileTable);
        registerFile(projectId, projectRoot, independentBarrel, fileTable);

        final var badSdkModule =
                new StdlibModuleSource(
                        "sdk",
                        ReadOnlyList.wrap(List.of("gfx")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "main.pbs",
                                                """
                                                declare host Gfx {
                                                  [Host(module = "gfx2d", name = "draw_pixel", version = 1)]
                                                  [Capability(name = "unknown_capability")]
                                                  fn draw_pixel(x: int, y: int) -> void;
                                                }
                                                """))),
                        "pub host Gfx;");
        final var frontendService =
                new PbsFrontendPhaseService(
                        resolverForMajor(9, badSdkModule), new InterfaceModuleLoader(3_000_000));

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        9,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                frontendService.compile(
                        ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsHostAdmissionErrors.E_HOST_UNKNOWN_CAPABILITY
                                                        .name())));
        assertEquals(1, irBackend.getFunctions().size());
        assertEquals("independent", irBackend.getFunctions().getFirst().name());
    }

    @Test
    void shouldResolveImportedPadFacadeAndTypedButton() throws IOException {
        final var projectRoot = tempDir.resolve("project-builtin-chain");
        final var sourceRoot = projectRoot.resolve("src");
        Files.createDirectories(sourceRoot);

        final var sourceFile = sourceRoot.resolve("main.pbs");
        final var modBarrel = sourceRoot.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Log } from @sdk:log;
                import { Pad, Button, Touch } from @sdk:input;

                [Frame]
                fn frame() -> void
                {
                    if (Pad.pressed(Button.A))
                    {
                        Log.debug("Hello World!");
                    }
                }
                """);
        Files.writeString(modBarrel, "pub fn frame() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("main")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors.E_SEM_INVALID_MEMBER_ACCESS
                                                        .name())));
        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors.E_SEM_APPLY_NON_CALLABLE_TARGET
                                                        .name())));
        final var frameExecutableOptional =
                irBackend.getExecutableFunctions().stream()
                        .filter(function -> "frame".equals(function.callableName()))
                        .findFirst();
        final var executableNames =
                irBackend.getExecutableFunctions().stream()
                        .map(function ->
                                function.callableName()
                                        + "@"
                                        + (function.moduleId().isNone()
                                                ? "-"
                                                : function.moduleId().getIndex()))
                        .toList();
        assertTrue(
                frameExecutableOptional.isPresent(),
                "diagnostics="
                        + diagnostics.stream().map(d -> d.getCode() + ":" + d.getMessage()).toList()
                        + " executableNames="
                        + executableNames);
        final var frameExecutable = frameExecutableOptional.orElseThrow();
        final var callableCalls =
                frameExecutable.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.CALL_FUNC)
                        .map(IRBackendExecutableFunction.Instruction::calleeCallableName)
                        .toList();
        final var intrinsicCalls =
                frameExecutable.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.CALL_INTRINSIC)
                        .toList();
        assertTrue(callableCalls.contains("Pad.pressed"));
        assertTrue(intrinsicCalls.isEmpty());
        final var pad =
                irBackend.getExecutableFunctions().stream()
                        .filter(f -> f.callableName().equals("Pad.pressed"))
                        .findFirst()
                        .orElseThrow();
        assertEquals(
                12, pad.instructions().stream().filter(i -> i.intrinsicCall() != null).count());
        assertTrue(
                pad.instructions().stream()
                        .filter(i -> i.intrinsicCall() != null)
                        .allMatch(i -> i.expectedArgSlots() == 0));
        assertTrue(
                irBackend.getExecutableFunctions().stream()
                        .anyMatch(function -> "frame".equals(function.callableName())),
                "diagnostics="
                        + diagnostics.stream().map(d -> d.getCode() + ":" + d.getMessage()).toList()
                        + " executableNames="
                        + executableNames);
    }

    @Test
    void shouldResolvePadAndTouchQueriesByOwnerIdentity() throws IOException {
        final var projectRoot = tempDir.resolve("project-intrinsic-owner-collision");
        final var sourceRoot = projectRoot.resolve("src");
        Files.createDirectories(sourceRoot);

        final var sourceFile = sourceRoot.resolve("main.pbs");
        final var modBarrel = sourceRoot.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Pad, Button, Touch } from @sdk:input;

                [Frame]
                fn frame() -> void
                {
                    Pad.pressed(Button.X);
                    Touch.x();
                }
                """);
        Files.writeString(modBarrel, "pub fn frame() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("main")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors
                                                        .E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE
                                                        .name())),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        final var frameExecutable =
                irBackend.getExecutableFunctions().stream()
                        .filter(function -> "frame".equals(function.callableName()))
                        .findFirst()
                        .orElseThrow();
        final var callableCalls =
                frameExecutable.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.CALL_FUNC)
                        .map(IRBackendExecutableFunction.Instruction::calleeCallableName)
                        .toList();
        final var intrinsicCalls =
                frameExecutable.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                                == p.studio.compiler.models
                                                        .IRBackendExecutableFunction.InstructionKind
                                                        .CALL_INTRINSIC
                                        && instruction.intrinsicCall() != null)
                        .map(instruction -> instruction.intrinsicCall().canonicalName())
                        .toList();
        assertTrue(callableCalls.contains("Pad.pressed"));
        assertTrue(intrinsicCalls.contains("input.touch.x"));
        assertFalse(intrinsicCalls.contains("input.pad"));
        final var pad =
                irBackend.getExecutableFunctions().stream()
                        .filter(f -> f.callableName().equals("Pad.pressed"))
                        .findFirst()
                        .orElseThrow();
        assertTrue(
                pad.instructions().stream()
                        .anyMatch(i ->
                                i.intrinsicCall() != null
                                        && i.intrinsicCall()
                                                .canonicalName()
                                                .equals("input.pad.x.pressed")));
    }

    @Test
    void shouldPassStoredButtonValuesToPadQueries() throws IOException {
        final var projectRoot = tempDir.resolve("project-intrinsic-local-builtin-receiver");
        final var sourceRoot = projectRoot.resolve("src");
        Files.createDirectories(sourceRoot);

        final var sourceFile = sourceRoot.resolve("main.pbs");
        final var modBarrel = sourceRoot.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                import { Pad, Button, Touch } from @sdk:input;

                [Frame]
                fn frame() -> void
                {
                    let button = Button.A;
                    Pad.pressed(button);
                    Touch.y();
                }
                """);
        Files.writeString(modBarrel, "pub fn frame() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("main")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        1,
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var irBackend =
                new PbsFrontendPhaseService()
                        .compile(
                                ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                diagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors
                                                        .E_SEM_EXEC_LOWERING_UNRESOLVED_CALLEE
                                                        .name())),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
        final var frameExecutable =
                irBackend.getExecutableFunctions().stream()
                        .filter(function -> "frame".equals(function.callableName()))
                        .findFirst()
                        .orElseThrow();
        final var callableCalls =
                frameExecutable.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                        == p.studio.compiler.models.IRBackendExecutableFunction
                                                .InstructionKind.CALL_FUNC)
                        .map(IRBackendExecutableFunction.Instruction::calleeCallableName)
                        .toList();
        final var intrinsicCalls =
                frameExecutable.instructions().stream()
                        .filter(instruction ->
                                instruction.kind()
                                                == p.studio.compiler.models
                                                        .IRBackendExecutableFunction.InstructionKind
                                                        .CALL_INTRINSIC
                                        && instruction.intrinsicCall() != null)
                        .map(instruction -> instruction.intrinsicCall().canonicalName())
                        .toList();
        assertTrue(callableCalls.contains("Pad.pressed"));
        assertTrue(intrinsicCalls.contains("input.touch.y"));
        assertFalse(intrinsicCalls.contains("input.touch"));
    }

    @Test
    void shouldReportInterModuleGlobalCycleThroughImportedAlias() throws IOException {
        final var projectRoot = tempDir.resolve("project-global-cycle-alias");
        final var sourceRoot = projectRoot.resolve("src");
        final var moduleAPath = sourceRoot.resolve("a");
        final var moduleBPath = sourceRoot.resolve("b");
        Files.createDirectories(moduleAPath);
        Files.createDirectories(moduleBPath);

        final var sourceA = moduleAPath.resolve("source.pbs");
        final var barrelA = moduleAPath.resolve("mod.barrel");
        Files.writeString(
                sourceA,
                """
                import { B as ImportedB } from @app:b;

                declare global A: int = ImportedB + 1;
                """);
        Files.writeString(barrelA, "pub global A;");

        final var sourceB = moduleBPath.resolve("source.pbs");
        final var barrelB = moduleBPath.resolve("mod.barrel");
        Files.writeString(
                sourceB,
                """
                import { A } from @app:a;

                declare global B: int = A + 1;
                """);
        Files.writeString(barrelB, "pub global B;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceA, fileTable);
        registerFile(projectId, projectRoot, barrelA, fileTable);
        registerFile(projectId, projectRoot, sourceB, fileTable);
        registerFile(projectId, projectRoot, barrelB, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        new PbsFrontendPhaseService()
                .compile(ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        final var cycleCount =
                diagnostics.stream()
                        .filter(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors.E_SEM_GLOBAL_CYCLIC_DEPENDENCY
                                                        .name()))
                        .count();
        assertEquals(
                2,
                cycleCount,
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void shouldRejectDuplicateFrameMarkersAcrossExecutableProject() throws IOException {
        final var projectRoot = tempDir.resolve("project-duplicate-frame-markers");
        final var sourceRoot = projectRoot.resolve("src");
        final var moduleAPath = sourceRoot.resolve("a");
        final var moduleBPath = sourceRoot.resolve("b");
        Files.createDirectories(moduleAPath);
        Files.createDirectories(moduleBPath);

        final var sourceA = moduleAPath.resolve("source.pbs");
        final var barrelA = moduleAPath.resolve("mod.barrel");
        Files.writeString(
                sourceA,
                """
                [Frame]
                fn frame_a() -> void { return; }
                """);
        Files.writeString(barrelA, "pub fn frame_a() -> void;");

        final var sourceB = moduleBPath.resolve("source.pbs");
        final var barrelB = moduleBPath.resolve("mod.barrel");
        Files.writeString(
                sourceB,
                """
                [Frame]
                fn frame_b() -> void { return; }
                """);
        Files.writeString(barrelB, "pub fn frame_b() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, sourceA, fileTable);
        registerFile(projectId, projectRoot, barrelA, fileTable);
        registerFile(projectId, projectRoot, sourceB, fileTable);
        registerFile(projectId, projectRoot, barrelB, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        new PbsFrontendPhaseService()
                .compile(ctx, diagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        final var duplicateFrameCount =
                diagnostics.stream()
                        .filter(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors.E_SEM_DUPLICATE_PROJECT_FRAME
                                                        .name()))
                        .count();
        assertEquals(
                1,
                duplicateFrameCount,
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void shouldRejectHostCallsInInitWithoutInitAllowedAndAcceptWhenPresent() throws IOException {
        final var projectRoot = tempDir.resolve("project-init-host-calls");
        final var sourceRoot = projectRoot.resolve("src");
        Files.createDirectories(sourceRoot);

        final var deniedSource = sourceRoot.resolve("denied.pbs");
        final var deniedBarrel = sourceRoot.resolve("mod.barrel");
        Files.writeString(
                deniedSource,
                """
                import { Gfx } from @sdk:gfx;

                [Init]
                fn boot() -> void {
                  Gfx.clear();
                }

                [Frame]
                fn frame() -> void { return; }
                """);
        Files.writeString(
                deniedBarrel,
                """
                pub fn boot() -> void;
                pub fn frame() -> void;
                """);

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        registerFile(projectId, projectRoot, deniedSource, fileTable);
        registerFile(projectId, projectRoot, deniedBarrel, fileTable);

        final var sdkModuleDenied =
                new StdlibModuleSource(
                        "sdk",
                        ReadOnlyList.wrap(List.of("gfx")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "gfx.pbs",
                                                """
                                                declare host Gfx {
                                                  [Host(module = "gfx2d", name = "clear", version = 1)]
                                                  fn clear() -> void;
                                                }
                                                """))),
                        "pub host Gfx;");
        final var deniedFrontendService =
                new PbsFrontendPhaseService(
                        resolverForMajor(11, sdkModuleDenied),
                        new InterfaceModuleLoader(3_200_000));

        final var deniedCtx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        11,
                        AppMode.Game);
        final var deniedDiagnostics = DiagnosticSink.empty();

        deniedFrontendService.compile(
                deniedCtx, deniedDiagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                deniedDiagnostics.stream()
                        .anyMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors.E_SEM_INIT_HOST_CALL_NOT_ALLOWED
                                                        .name())),
                deniedDiagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());

        final var allowedProjectRoot = tempDir.resolve("project-init-host-calls-allowed");
        final var allowedSourceRoot = allowedProjectRoot.resolve("src");
        Files.createDirectories(allowedSourceRoot);
        final var allowedSource = allowedSourceRoot.resolve("main.pbs");
        final var allowedBarrel = allowedSourceRoot.resolve("mod.barrel");
        Files.writeString(
                allowedSource,
                """
                import { Gfx } from @sdk:gfx;

                [Init]
                fn boot() -> void {
                  Gfx.clear();
                }

                [Frame]
                fn frame() -> void { return; }
                """);
        Files.writeString(
                allowedBarrel,
                """
                pub fn boot() -> void;
                pub fn frame() -> void;
                """);

        final var allowedProjectTable = new ProjectTable();
        final var allowedFileTable = new FileTable(1);
        final var allowedProjectId =
                allowedProjectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(allowedProjectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(allowedSourceRoot)))
                                .build());
        registerFile(allowedProjectId, allowedProjectRoot, allowedSource, allowedFileTable);
        registerFile(allowedProjectId, allowedProjectRoot, allowedBarrel, allowedFileTable);

        final var sdkModuleAllowed =
                new StdlibModuleSource(
                        "sdk",
                        ReadOnlyList.wrap(List.of("gfx")),
                        ReadOnlyList.wrap(
                                List.of(
                                        new StdlibModuleSource.SourceFile(
                                                "gfx.pbs",
                                                """
                                                declare host Gfx {
                                                  [Host(module = "gfx2d", name = "clear", version = 1)]
                                                  [InitAllowed]
                                                  fn clear() -> void;
                                                }
                                                """))),
                        "pub host Gfx;");
        final var allowedFrontendService =
                new PbsFrontendPhaseService(
                        resolverForMajor(12, sdkModuleAllowed),
                        new InterfaceModuleLoader(3_300_000));

        final var allowedCtx =
                new FrontendPhaseContext(
                        allowedProjectTable,
                        allowedFileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(allowedProjectId))),
                        12,
                        AppMode.Game);
        final var allowedDiagnostics = DiagnosticSink.empty();

        allowedFrontendService.compile(
                allowedCtx, allowedDiagnostics, LogAggregator.empty(), BuildingIssueSink.empty());

        assertTrue(
                allowedDiagnostics.stream()
                        .noneMatch(d ->
                                d.getCode()
                                        .equals(
                                                PbsSemanticsErrors.E_SEM_INIT_HOST_CALL_NOT_ALLOWED
                                                        .name())),
                allowedDiagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void shouldProduceInlineHintsForEligibleInferredLetBindings() throws IOException {
        final var projectRoot = tempDir.resolve("project-inline-hints");
        final var sourceRoot = projectRoot.resolve("src");
        Files.createDirectories(sourceRoot);

        final var sourceFile = sourceRoot.resolve("main.pbs");
        final var modBarrel = sourceRoot.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                declare struct Player(score: int);
                declare error Failure {
                  Boom;
                }

                fn fetch_pair() -> result<Failure> (left: int, right: int) {
                  return ok((left: 1, right: 2));
                }

                fn main() -> void {
                  let scalar = 1;
                  let player = new Player(1);
                  let maybe = some(1);
                  let pair = (left: 1, right: 2);
                  let outcome = fetch_pair();
                  return;
                }
                """);
        Files.writeString(modBarrel, "pub fn main() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        final var sourceFileId = registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var inlineHintsByFile =
                PbsFrontendPhaseService.inlineHintsByFile(
                        ctx, diagnostics, BuildingIssueSink.empty());
        final var sourceHints = inlineHintsByFile.get(sourceFileId);
        assertNotNull(
                sourceHints,
                () ->
                        "diagnostics="
                                + diagnostics.stream()
                                        .map(d -> d.getCode() + ":" + d.getMessage())
                                        .toList()
                                + ", keys="
                                + inlineHintsByFile.keySet());
        final var labels = sourceHints.asList().stream().map(PbsInlineHintSurface::label).toList();

        assertEquals(
                List.of(
                        "int",
                        "Player",
                        "optional int",
                        "(left: int, right: int)",
                        "result<Failure> (left: int, right: int)"),
                labels);
        assertEquals(
                0,
                diagnostics.errorCount(),
                diagnostics.stream()
                        .map(d -> d.getCode() + ":" + d.getMessage())
                        .toList()
                        .toString());
    }

    @Test
    void shouldSuppressInlineHintsForExplicitlyTypedLetBindings() throws IOException {
        final var projectRoot = tempDir.resolve("project-inline-hints-explicit");
        final var sourceRoot = projectRoot.resolve("src");
        Files.createDirectories(sourceRoot);

        final var sourceFile = sourceRoot.resolve("main.pbs");
        final var modBarrel = sourceRoot.resolve("mod.barrel");
        Files.writeString(
                sourceFile,
                """
                fn main() -> void {
                  let inferred = 1;
                  let explicit: int = 2;
                  return;
                }
                """);
        Files.writeString(modBarrel, "pub fn main() -> void;");

        final var projectTable = new ProjectTable();
        final var fileTable = new FileTable(1);
        final var projectId =
                projectTable.register(
                        ProjectDescriptor.builder()
                                .rootPath(projectRoot)
                                .name("app")
                                .version("1.0.0")
                                .sourceRoots(ReadOnlyList.wrap(List.of(sourceRoot)))
                                .build());

        final var sourceFileId = registerFile(projectId, projectRoot, sourceFile, fileTable);
        registerFile(projectId, projectRoot, modBarrel, fileTable);

        final var ctx =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        new BuildStack(ReadOnlyList.wrap(List.of(projectId))),
                        AppMode.Game);
        final var diagnostics = DiagnosticSink.empty();

        final var inlineHints =
                PbsFrontendPhaseService.inlineHintsByFile(
                                ctx, diagnostics, BuildingIssueSink.empty())
                        .get(sourceFileId);

        assertEquals(1, inlineHints.size());
        assertEquals("int", inlineHints.getFirst().label());
        assertEquals("type", inlineHints.getFirst().category());
    }

    private FileId registerFile(
            final ProjectId projectId,
            final Path projectRoot,
            final Path file,
            final FileTable fileTable)
            throws IOException {
        final BasicFileAttributes attributes =
                Files.readAttributes(file, BasicFileAttributes.class);
        return fileTable.register(
                new SourceHandle(
                        projectId,
                        projectRoot.relativize(file),
                        file,
                        attributes.size(),
                        attributes.lastModifiedTime().toMillis(),
                        SourceProviderFactory.filesystem()));
    }

    private StdlibEnvironmentResolver resolverForMajor(
            final int acceptedStdlib, final StdlibModuleSource... modules) {
        final var byModuleKey = new HashMap<String, StdlibModuleSource>();
        for (final var module : modules) {
            byModuleKey.put(moduleKey(module.project(), module.pathSegments()), module);
        }
        return (stdlib, target) -> {
            if (stdlib != acceptedStdlib) {
                return (project, pathSegments) -> Optional.empty();
            }
            return new StdlibEnvironment() {
                @Override
                public Optional<StdlibModuleSource> resolveModule(
                        final String project, final ReadOnlyList<String> pathSegments) {
                    return Optional.ofNullable(byModuleKey.get(moduleKey(project, pathSegments)));
                }
            };
        };
    }

    private String moduleKey(final String project, final ReadOnlyList<String> pathSegments) {
        return project + ":" + String.join("/", pathSegments.asList());
    }
}
