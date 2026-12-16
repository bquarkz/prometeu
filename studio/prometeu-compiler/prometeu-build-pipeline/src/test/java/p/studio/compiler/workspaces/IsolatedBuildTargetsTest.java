package p.studio.compiler.workspaces;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.compiler.messages.*;
import p.studio.compiler.models.*;
import p.studio.compiler.utilities.SourceProviderFactory;
import p.studio.utilities.logs.LogAggregator;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class IsolatedBuildTargetsTest {
    @TempDir Path root;
    @BeforeEach void fixture()throws Exception {
        root=root.toRealPath();
        write("prometeu.json","""
            {"name":"fixture","version":"1.0.0","language":"pbs","stdlib":"1","target":"Game","manifest_version":2,"app_id":"12345678-1234-4234-8234-1234deadbeef","identity_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","dependencies":[],
             "testTargets":{"schemaVersion":1,"targets":[
              {"id":"life","entrypoint":"tests/life/main.pbs","sourceRoots":["src","tests/life"],"supportRoots":["tests/support"],"exclusions":["src/main.pbs"],"cases":["health"],"logTag":41000},
              {"id":"shop-save","entrypoint":"tests/shop/main.pbs","sourceRoots":["src","tests/shop"],"supportRoots":["tests/support"],"exclusions":["src/main.pbs"],"cases":["save"],"logTag":41001}]}}
            """);
        write("src/main.pbs","[Frame] fn frame() -> void {}\n");
        write("src/mod.barrel","pub fn frame() -> void;\n");
        write("src/domain/main.pbs","fn alive() -> bool { return true; }\n");
        write("src/domain/mod.barrel","pub fn alive() -> bool;\n");
        write("tests/life/main.pbs","import { alive } from @fixture:domain; import { check } from @fixture:assert; [Frame] fn frame() -> void { let health: bool = check(alive()); }\n");
        write("tests/shop/main.pbs","import { alive } from @fixture:domain; import { check } from @fixture:assert; [Frame] fn frame() -> void { let saved: bool = check(alive()); }\n");
        write("tests/support/assert/main.pbs","fn check(value: bool) -> bool { return value; }\n");
        write("tests/support/assert/mod.barrel","pub fn check(value: bool) -> bool;\n");
    }
    BuilderPipelineContext context(String target) {
        return BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false,root.toString(),"core-v1",SourceProviderFactory.filesystem(),target));
    }
    @Test void twoTargetsAndDefaultProductionUseSameResolverWithoutChangingSourcesOrMachineIdentity()throws Exception {
        var before=hashes();
        for(var target:List.of("life","shop-save","production")) {
            var ctx=context(target);p.studio.compiler.models.CompileResult compiled;
            try {compiled=p.studio.test.RustBackendPipeline.create().compile(ctx,LogAggregator.empty());}
            catch(p.studio.compiler.exceptions.BuildException failure){throw new AssertionError(target+": "+failure.getDiagnostics().stream().map(i->i.getCode()+": "+i.getMessage()).toList(),failure);}
            assertTrue(compiled.diagnostics().stream().noneMatch(BuildingIssue::isError),compiled.diagnostics().toString());
            assertEquals(target,ctx.resolvedWorkspace.buildTargetId());assertEquals(p.studio.AppMode.Game,ctx.resolvedWorkspace.target());
            var paths=paths(ctx);assertTrue(paths.contains("src/domain/main.pbs"));assertTrue(paths.contains("src/mod.barrel"));
            if(target.equals("production")) {
                assertTrue(paths.contains("src/main.pbs"));assertTrue(paths.stream().noneMatch(p->p.startsWith("tests/")));assertNull(ctx.resolvedWorkspace.mainProject().getEntrypoint());
            }else {
                assertFalse(paths.contains("src/main.pbs"));assertTrue(paths.contains("tests/support/assert/main.pbs"));
                assertTrue(paths.contains(target.equals("life")?"tests/life/main.pbs":"tests/shop/main.pbs"));
                assertFalse(paths.contains(target.equals("life")?"tests/shop/main.pbs":"tests/life/main.pbs"));
                assertEquals(root.resolve(target.equals("life")?"tests/life/main.pbs":"tests/shop/main.pbs"),ctx.resolvedWorkspace.mainProject().getEntrypoint());
            }
            assertEquals(before,hashes());
        }
        var omitted=BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false,root.toString()));
        p.studio.test.RustBackendPipeline.create().compile(omitted,LogAggregator.empty());assertEquals("production",omitted.resolvedWorkspace.buildTargetId());
        assertFalse(Files.exists(root.resolve("build")),"Compile-only target validation must not publish output");
    }
    @Test
    void queryAndCompilerAdmitTheSameEffectiveSources() throws Exception {
        final var query = ProjectSourceQuery.inspectAll(root, () -> {});
        assertEquals(ProjectSourceQuery.State.COMPLETE, query.state(), query.targets()::toString);

        for (final var target : query.targets()) {
            final var ctx = context(target.targetId());
            p.studio.test.RustBackendPipeline.create().compile(ctx, LogAggregator.empty());
            final var projectId = ctx.resolvedWorkspace.mainProjectId();
            final var descriptor = ctx.resolvedWorkspace.mainProject();
            final var handles = ctx.fileTable.getFiles(projectId).stream()
                    .map(ctx.fileTable::get)
                    .filter(handle -> !handle.getRelativePath().startsWith("@generated"))
                    .toList();
            assertEquals(handles.stream().map(SourceHandle::getCanonPath).toList(),
                    target.files().stream().map(file -> file.location().canonicalPath()).toList());
            assertEquals(ProjectOrganization.fromAdmittedSources(descriptor, handles), target.inventory().orElseThrow());
        }
    }

    @Test void includedBadSourceIsDiagnosedAtItsOriginalPathAndDoesNotAffectSiblingOrProduction()throws Exception {
        write("tests/life/bad.pbs","fn broken( this is invalid\n");var before=hashes();var ctx=context("life");
        var analysis=BuilderPipelineService.INSTANCE.analyze(ctx,LogAggregator.empty());
        assertTrue(analysis.diagnostics().stream().anyMatch(BuildingIssue::isError));
        assertTrue(analysis.diagnostics().stream().filter(i->i.getFileId()!=null)
                .anyMatch(i->ctx.fileTable.get(new p.studio.compiler.source.identifiers.FileId(i.getFileId())).getCanonPath().equals(root.resolve("tests/life/bad.pbs"))));
        assertEquals(before,hashes());
        assertDoesNotThrow(()->p.studio.test.RustBackendPipeline.create().compile(context("shop-save"),LogAggregator.empty()));
        assertDoesNotThrow(()->p.studio.test.RustBackendPipeline.create().compile(context("production"),LogAggregator.empty()));
    }
    @Test void selectedEntrypointOwnsFrameAndOrdinaryModuleVisibilityStillApplies()throws Exception {
        write("tests/life/main.pbs","fn helper() -> void {}\n");write("tests/life/driver.pbs","[Frame] fn frame() -> void {}\n");
        var invalid=BuilderPipelineService.INSTANCE.analyze(context("life"),LogAggregator.empty());
        assertTrue(invalid.diagnostics().stream().anyMatch(i->i.getCode().equals("E_SEM_TEST_TARGET_ENTRYPOINT")));
        Files.delete(root.resolve("tests/life/driver.pbs"));
        write("src/private/main.pbs","fn secret() -> int { return 42; }\n");write("src/private/mod.barrel","");
        write("tests/life/main.pbs","import { secret } from @fixture:private; [Frame] fn frame() -> void { let value: int = secret(); }\n");
        assertTrue(BuilderPipelineService.INSTANCE.analyze(context("life"),LogAggregator.empty()).diagnostics().stream().anyMatch(BuildingIssue::isError));
    }
    @Test void exactExclusionsAndCanonicalSourceScopeAreValidatedBeforeCompiling()throws Exception {
        assertThrows(p.studio.compiler.exceptions.BuildException.class,()->p.studio.test.RustBackendPipeline.create().compile(context("missing"),LogAggregator.empty()));
        var manifest=Files.readString(root.resolve("prometeu.json"));
        write("prometeu.json",manifest.replace("\"exclusions\":[\"src/main.pbs\"]","\"exclusions\":[\"src/missing.pbs\"]"));
        assertThrows(p.studio.compiler.exceptions.BuildException.class,()->p.studio.test.RustBackendPipeline.create().compile(context("life"),LogAggregator.empty()));
        write("prometeu.json",manifest.replace("\"sourceRoots\":[\"src\",\"tests/life\"]","\"sourceRoots\":[\"src\",\"tests/escape\"]"));
        Path external=Files.createTempDirectory("outside-target-");
        try {Files.createSymbolicLink(root.resolve("tests/escape"),external);
            assertThrows(p.studio.compiler.exceptions.BuildException.class,()->p.studio.test.RustBackendPipeline.create().compile(context("life"),LogAggregator.empty()));
        }finally{Files.deleteIfExists(external);}
    }
    void write(String path,String text)throws Exception {var file=root.resolve(path);Files.createDirectories(file.getParent());Files.writeString(file,text);}
    Set<String> paths(BuilderPipelineContext ctx) {
        var result=new HashSet<String>();for(var file:ctx.fileTable.values())if(file.getCanonPath().startsWith(root))result.add(root.relativize(file.getCanonPath()).toString());return result;
    }
    Map<String,String> hashes()throws Exception {
        var result=new TreeMap<String,String>();try(var files=Files.walk(root)) {for(var f:files.filter(Files::isRegularFile).toList())result.put(root.relativize(f).toString(),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f))));}return result;
    }
}
