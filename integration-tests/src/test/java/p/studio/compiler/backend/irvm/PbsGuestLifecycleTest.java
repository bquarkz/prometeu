package p.studio.compiler.backend.irvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.lifecycle.LifecycleAssemblerService;
import p.studio.compiler.messages.*;
import p.studio.compiler.models.*;
import p.studio.compiler.pbs.PbsFrontendCompiler;
import p.studio.compiler.pbs.lexer.PbsLexer;
import p.studio.compiler.pbs.parser.PbsParser;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.identifiers.*;
import p.studio.compiler.source.tables.*;
import p.studio.compiler.workspaces.BuilderPipelineService;
import p.studio.test.PbxInspector;
import p.studio.test.RustBackendPipeline;
import p.studio.test.RustFixtureCompiler;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyList;

@Tag("integration")
class PbsGuestLifecycleTest {
    private static Path directory() {
        return Path.of(System.getProperty("pbs.registryConformanceDirectory"));
    }

    private static final String BASE =
            """
            declare global trace: int = 0;
            declare global inits: int = 0;
            declare global stage: int = 0;
            declare global kept: array<int> = new array<int>(1);
            fn BeforePause() -> void {}
            fn BeforeResume() -> void {}
            [Init] fn init() -> void { inits += 1; stage = 10; kept[0] = 7; }
            fn effect(delta: int) -> void {
                let action = fn [delta]() -> int { return delta; };
                kept[0] = (kept[0] else 0) + action();
            }
            fn readTrace() -> int { return trace * 10000 + inits * 100 + (kept[0] else 0); }
            [Frame] fn frame() -> void {
                if inits != 1 or stage == 20 { let fail = 1 / 0; }
                stage = 10;
                FRAME_BODY
            }
            """;

    private static String pause() {
        return """
        [BeforePause] fn arbitraryPauseName() -> void {
            if stage != 10 { let fail = 1 / 0; }
            stage = 20; trace = trace * 10 + 2; effect(2);
        }
        """;
    }

    private static String resume(boolean hasPause) {
        return """
        [BeforeResume] fn arbitraryResumeName() -> void {
            if stage != EXPECTED { let fail = 1 / 0; }
            stage = 30; trace = trace * 10 + 3; effect(3);
        }
        """
                .replace("EXPECTED", hasPause ? "20" : "10");
    }

    private static void compile(String name, String source, boolean pause, boolean resume)
            throws Exception {
        var diagnostics = DiagnosticSink.empty();
        var id = new FileId(0);
        var moduleId = new ModuleId(0);
        var ast = PbsParser.parse(PbsLexer.lex(source, id, diagnostics), id, diagnostics);
        var file =
                new PbsFrontendCompiler()
                        .compileParsedFile(
                                id,
                                ast,
                                diagnostics,
                                SourceKind.PROJECT,
                                moduleId,
                                ReadOnlyList.from(
                                        new ModuleReference("test", ReadOnlyList.from("main"))),
                                HostAdmissionContext.permissiveDefault(),
                                FESurfaceContext.empty(),
                                new NameTable());
        assertFalse(
                diagnostics.hasErrors(),
                () ->
                        diagnostics.stream()
                                .map(d -> d.getCode() + ":" + d.getMessage())
                                .toList()
                                .toString());
        var aggregator = IRBackend.aggregator();
        aggregator.merge(file);
        var backend = aggregator.lifecycleModuleOrder(ReadOnlyList.from(moduleId)).emit();
        var issues = BuildingIssueSink.empty();
        var assembled = new LifecycleAssemblerService().assemble(backend, issues);
        assertFalse(issues.hasErrors(), issues.asCollection().toString());
        Files.createDirectories(directory());
        Files.writeString(directory().resolve("pbs-lifecycle-" + name + ".pbs"), source);
        var output = RustFixtureCompiler.compile(assembled);
        var image = PbxInspector.inspect(output);
        var functions = image.path("functions");
        assertEquals("None", functions.get(0).path("role").asText());
        for (var role : List.of("BeforePause", "BeforeResume")) {
            int found = 0;
            for (int i = 0; i < functions.size(); i++) {
                var f = functions.get(i);
                if (!f.path("role").asText().equals(role)) continue;
                found++;
                assertNotEquals(0, i);
                assertEquals(0, f.path("parameterCount").asInt());
                assertTrue(f.path("resultTypes").isEmpty());
                assertEquals(0, f.path("captureCount").asInt());
            }
            assertEquals((role.equals("BeforePause") ? pause : resume) ? 1 : 0, found);
        }
        var prefix = "pbs-lifecycle-" + name;
        Files.write(directory().resolve(prefix + ".pbx"), output);
        boolean effect = false;
        for (var entry : image.path("debug").path("function_names")) {
            var functionName = entry.get(1).asText();
            if (functionName.contains("readTrace"))
                Files.writeString(directory().resolve(prefix + ".probe"), entry.get(0).asText());
            if (functionName.contains("effect")) effect = true;
        }
        if ((pause || resume) && !name.startsWith("synthetic-")) assertTrue(effect);
    }

    @Test
    void sourceHooksSurviveAssemblyOptimizationAndExecuteWithNoCallers() throws Exception {
        for (var name : List.of("both", "pause", "resume", "none")) {
            boolean p = name.equals("both") || name.equals("pause"),
                    r = name.equals("both") || name.equals("resume");
            // A pause-only image legitimately resumes without a hook resetting its guest stage.
            var base = BASE.replace("FRAME_BODY", "");
            if (!r) base = base.replace(" or stage == 20", "");
            compile(name, base + (p ? pause() : "") + (r ? resume(p) : ""), p, r);
        }
        compile(
                "direct",
                BASE.replace("FRAME_BODY", "arbitraryPauseName(); arbitraryResumeName();")
                        + pause()
                        + resume(true),
                true,
                true);
        compile(
                "trap",
                BASE.replace("FRAME_BODY", "")
                        + pause().replace("effect(2);", "effect(2); let fail = 1 / 0;")
                        + resume(true),
                true,
                true);
        compile(
                "fuel",
                BASE.replace("FRAME_BODY", "")
                        + pause().replace("effect(2);", "effect(2); while true { stage = 20; }")
                        + resume(true),
                true,
                true);
        compile(
                "slices",
                BASE.replace("FRAME_BODY", "")
                        + pause().replace(
                                        "effect(2);",
                                        "effect(2); for i: int from 0 until 20000 { stage = 20; }")
                        + resume(true),
                true,
                true);
    }

    @Test
    void importedHooksAreUniqueByDeclarationAndDoNotRequireFrameColocation(@TempDir Path root)
            throws Exception {
        Files.createDirectories(root.resolve("src/hooks"));
        Files.createDirectories(root.resolve("src/facade"));
        Files.writeString(
                root.resolve("prometeu.json"),
                """
                {"name":"app","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[]}
                """);
        Files.writeString(root.resolve("src/mod.barrel"), "pub fn frame() -> void;");
        Files.writeString(root.resolve("src/hooks/mod.barrel"), "pub fn selected() -> void;");
        Files.writeString(
                root.resolve("src/hooks/main.pbs"), "[BeforePause] fn selected() -> void {}");
        Files.writeString(root.resolve("src/facade/mod.barrel"), "pub fn selected() -> void;");
        Files.writeString(
                root.resolve("src/facade/main.pbs"), "import { selected } from @app:hooks;");
        Files.writeString(
                root.resolve("src/main.pbs"),
                """
                import { selected as first } from @app:hooks;
                import { selected as second } from @app:facade;
                [Frame] fn frame() -> void {}
                """);
        var result = project(root);
        assertFalse(
                result.diagnostics().stream().anyMatch(d -> d.isError()),
                result.diagnostics().toString());
        Files.write(directory().resolve("pbs-lifecycle-imports.pbx"), result.bytecodeBytes());
        Files.writeString(
                root.resolve("src/duplicate.pbs"), "[BeforePause] fn conflicting() -> void {}");
        var conflict =
                BuilderPipelineService.INSTANCE.analyze(
                        BuilderPipelineContext.fromConfig(
                                new BuilderPipelineConfig(false, root.toString())),
                        LogAggregator.empty());
        assertTrue(
                conflict.diagnostics().stream()
                        .anyMatch(d -> d.isError() && d.getMessage().contains("BeforePause")),
                conflict.diagnostics().toString());
    }

    private static CompileResult project(Path root) {
        return RustBackendPipeline.create()
                .compile(
                        BuilderPipelineContext.fromConfig(
                                new BuilderPipelineConfig(false, root.toString())),
                        LogAggregator.empty());
    }

    @Test
    void syntheticPbxSyncFixturesCoverDirectAndTransitiveRejection() throws Exception {
        // Compile valid PBS and insert FRAME_SYNC into the designated hook or callee.
        for (boolean transitive : new boolean[] {false, true}) {
            String suffix = transitive ? "transitive" : "direct";
            String helper = transitive ? "fn helper() -> void { let marker = 314159; }" : "";
            String hook = transitive ? "helper();" : "let marker = 314159;";
            compile(
                    "synthetic-" + suffix,
                    "[Frame] fn frame() -> void {} "
                            + helper
                            + " [BeforePause] fn pause() -> void { "
                            + hook
                            + " }",
                    true,
                    false);
            var compiled =
                    Files.readAllBytes(
                            directory().resolve("pbs-lifecycle-synthetic-" + suffix + ".pbx"));
            Files.write(
                    directory().resolve("synthetic-lifecycle-sync-" + suffix + ".pbx"),
                    RustFixtureCompiler.withTestSafepoint(compiled));
        }
    }
}
