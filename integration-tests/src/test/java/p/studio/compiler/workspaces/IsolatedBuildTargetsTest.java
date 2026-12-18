package p.studio.compiler.workspaces;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.AppMode;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.*;
import p.studio.compiler.models.*;
import p.studio.compiler.models.CompileResult;
import p.studio.compiler.source.identifiers.FileId;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.test.RustBackendPipeline;
import p.studio.utilities.logs.LogAggregator;

class IsolatedBuildTargetsTest {
    @TempDir Path root;

    @BeforeEach
    void fixture() throws Exception {
        root = root.toRealPath();
        write(
                "prometeu.json",
                """
                {"name":"fixture","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[],
                 "testTargets":{"schemaVersion":1,"targets":[
                  {"id":"life","entrypoint":"tests/life/main.pbs","sourceRoots":["src","tests/life"],"supportRoots":["tests/support"],"exclusions":["src/main.pbs"],"cases":["health"],"logTag":41000},
                  {"id":"shop-save","entrypoint":"tests/shop/main.pbs","sourceRoots":["src","tests/shop"],"supportRoots":["tests/support"],"exclusions":["src/main.pbs"],"cases":["save"],"logTag":41001}]}}
                """);
        write("src/main.pbs", "[Frame] fn frame() -> void {}\n");
        write("src/mod.barrel", "pub fn frame() -> void;\n");
        write("src/domain/main.pbs", "fn alive() -> bool { return true; }\n");
        write("src/domain/mod.barrel", "pub fn alive() -> bool;\n");
        write(
                "tests/life/main.pbs",
                "import { alive } from @fixture:domain; import { check } from @fixture:assert; [Frame] fn frame() -> void { let health: bool = check(alive()); }\n");
        write(
                "tests/shop/main.pbs",
                "import { alive } from @fixture:domain; import { check } from @fixture:assert; [Frame] fn frame() -> void { let saved: bool = check(alive()); }\n");
        write("tests/support/assert/main.pbs", "fn check(value: bool) -> bool { return value; }\n");
        write("tests/support/assert/mod.barrel", "pub fn check(value: bool) -> bool;\n");
    }

    BuilderPipelineContext context(String target) {
        return BuilderPipelineContext.fromConfig(
                new BuilderPipelineConfig(
                        false,
                        root.toString(),
                        "core-v1",
                        SourceProviderFactory.filesystem(),
                        target));
    }

    @Test
    void twoTargetsAndDefaultProductionUseSameResolverWithoutChangingSourcesOrMachineIdentity()
            throws Exception {
        var before = hashes();
        final var query = ProjectSourceQuery.inspectAll(root, () -> {});
        assertEquals(ProjectSourceQuery.State.COMPLETE, query.state(), query.targets()::toString);
        assertEquals(
                Set.of("life", "shop-save", "production"),
                query.targets().stream()
                        .map(ProjectSourceQuery.TargetSources::targetId)
                        .collect(Collectors.toSet()));
        for (var target : List.of("life", "shop-save", "production")) {
            var ctx = context(target);
            CompileResult compiled;
            try {
                compiled = RustBackendPipeline.create().compile(ctx, LogAggregator.empty());
            } catch (BuildException failure) {
                throw new AssertionError(
                        target
                                + ": "
                                + failure.getDiagnostics().stream()
                                        .map(i -> i.getCode() + ": " + i.getMessage())
                                        .toList(),
                        failure);
            }
            assertTrue(
                    compiled.diagnostics().stream().noneMatch(BuildingIssue::isError),
                    compiled.diagnostics().toString());
            final var inspected =
                    query.targets().stream()
                            .filter(item -> item.targetId().equals(target))
                            .findFirst()
                            .orElseThrow();
            final var handles =
                    ctx.fileTable.getFiles(ctx.resolvedWorkspace.mainProjectId()).stream()
                            .map(ctx.fileTable::get)
                            .filter(handle -> !handle.getRelativePath().startsWith("@generated"))
                            .toList();
            assertEquals(
                    handles.stream().map(SourceHandle::getCanonPath).toList(),
                    inspected.files().stream()
                            .map(file -> file.location().canonicalPath())
                            .toList());
            assertEquals(
                    ProjectOrganization.fromAdmittedSources(
                            ctx.resolvedWorkspace.mainProject(), handles),
                    inspected.inventory().orElseThrow());
            assertEquals(target, ctx.resolvedWorkspace.buildTargetId());
            assertEquals(AppMode.Game, ctx.resolvedWorkspace.target());
            var paths = paths(ctx);
            assertTrue(paths.contains("src/domain/main.pbs"));
            assertTrue(paths.contains("src/mod.barrel"));
            if (target.equals("production")) {
                assertTrue(paths.contains("src/main.pbs"));
                assertTrue(paths.stream().noneMatch(p -> p.startsWith("tests/")));
                assertNull(ctx.resolvedWorkspace.mainProject().getEntrypoint());
            } else {
                assertFalse(paths.contains("src/main.pbs"));
                assertTrue(paths.contains("tests/support/assert/main.pbs"));
                assertTrue(
                        paths.contains(
                                target.equals("life")
                                        ? "tests/life/main.pbs"
                                        : "tests/shop/main.pbs"));
                assertFalse(
                        paths.contains(
                                target.equals("life")
                                        ? "tests/shop/main.pbs"
                                        : "tests/life/main.pbs"));
                assertEquals(
                        root.resolve(
                                target.equals("life")
                                        ? "tests/life/main.pbs"
                                        : "tests/shop/main.pbs"),
                        ctx.resolvedWorkspace.mainProject().getEntrypoint());
            }
            assertEquals(before, hashes());
        }
        var omitted =
                BuilderPipelineContext.fromConfig(
                        new BuilderPipelineConfig(false, root.toString()));
        RustBackendPipeline.create().compile(omitted, LogAggregator.empty());
        assertEquals("production", omitted.resolvedWorkspace.buildTargetId());
        assertFalse(
                Files.exists(root.resolve("build")),
                "Compile-only target validation must not publish output");
    }

    @Test
    void includedBadSourceIsDiagnosedAtItsOriginalPathAndDoesNotAffectSiblingOrProduction()
            throws Exception {
        write("tests/life/bad.pbs", "fn broken( this is invalid\n");
        var before = hashes();
        var ctx = context("life");
        var analysis = BuilderPipelineService.INSTANCE.analyze(ctx, LogAggregator.empty());
        assertTrue(analysis.diagnostics().stream().anyMatch(BuildingIssue::isError));
        assertTrue(
                analysis.diagnostics().stream()
                        .filter(i -> i.getFileId() != null)
                        .anyMatch(i ->
                                ctx.fileTable
                                        .get(new FileId(i.getFileId()))
                                        .getCanonPath()
                                        .equals(root.resolve("tests/life/bad.pbs"))));
        assertEquals(before, hashes());
        assertDoesNotThrow(() ->
                RustBackendPipeline.create().compile(context("shop-save"), LogAggregator.empty()));
        assertDoesNotThrow(() ->
                RustBackendPipeline.create().compile(context("production"), LogAggregator.empty()));
    }

    void write(String path, String text) throws Exception {
        var file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    Set<String> paths(BuilderPipelineContext ctx) {
        var result = new HashSet<String>();
        for (var file : ctx.fileTable.values())
            if (file.getCanonPath().startsWith(root))
                result.add(root.relativize(file.getCanonPath()).toString());
        return result;
    }

    Map<String, String> hashes() throws Exception {
        var result = new TreeMap<String, String>();
        try (var files = Files.walk(root)) {
            for (var f : files.filter(Files::isRegularFile).toList())
                result.put(
                        root.relativize(f).toString(),
                        HexFormat.of()
                                .formatHex(
                                        MessageDigest.getInstance("SHA-256")
                                                .digest(Files.readAllBytes(f))));
        }
        return result;
    }
}
