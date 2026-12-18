package p.studio.compiler.workspaces;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import p.studio.AppMode;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.*;
import p.studio.compiler.models.*;
import p.studio.compiler.source.diagnostics.*;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.source.tables.FileTable;
import p.studio.utilities.logs.LogAggregator;

class CompilerFailurePayloadTest {
    @Test
    void rejectedAnalysisMustReturnIssuesWithoutSuccessOrLaterStages() {
        var log = new ArrayList<String>();
        var pipeline =
                pipeline(
                        List.of(new Rejected()),
                        List.of((ctx, logs) -> fail("compile must not run")),
                        List.of());
        var snapshot = pipeline.analyze(context("left"), LogAggregator.with(log::add));
        assertEquals("E_SEM_FIXTURE", snapshot.diagnostics().getFirst().getCode());
        assertEquals("Rejected", snapshot.diagnostics().getFirst().getContext().stageId());
        assertTrue(log.stream().noneMatch(line -> line.contains("completed successfully")));
    }

    @Test
    void compileMustPreserveAnalysisDiagnosticsAndIndependentSourceIdentities() {
        var pipeline =
                pipeline(
                        List.of(new Rejected()),
                        List.of((ctx, logs) -> fail("compile must not run")),
                        List.of());
        var left = context("left");
        var right = context("right");
        var a =
                assertThrows(
                        BuildException.class, () -> pipeline.compile(left, LogAggregator.empty()));
        var b =
                assertThrows(
                        BuildException.class, () -> pipeline.compile(right, LogAggregator.empty()));
        left.fileTable = null;
        right.fileTable = null;
        assertTrue(a.hasDiagnosticPayload());
        assertEquals("Rejected", a.getFailedStage());
        assertEquals("E_SEM_FIXTURE", a.getDiagnostics().getFirst().getCode());
        assertEquals("/left/main.pbs", a.getSourceReferences().get(0).canonicalPath());
        assertEquals("/right/main.pbs", b.getSourceReferences().get(0).canonicalPath());
        assertEquals(
                FailureKind.PROGRAM_REJECTION,
                a.getDiagnostics().getFirst().getContext().failureKind());
    }

    @Test
    void failFastCompileAndBuildMustPreserveEarlierWarnings() {
        PipelineStage warning =
                (ctx, logs) ->
                        BuildingIssueSink.empty()
                                .report(b -> b.code("W_FIXTURE").message("warning"));
        var compile =
                pipeline(
                        List.of(warning),
                        List.of(new Rejected()),
                        List.of((ctx, logs) -> fail("build must not run")));
        var a =
                assertThrows(
                        BuildException.class,
                        () -> compile.compile(context("compile"), LogAggregator.empty()));
        assertEquals(
                List.of("W_FIXTURE", "E_SEM_FIXTURE"),
                a.getDiagnostics().stream().map(BuildingIssue::getCode).toList());
        var build =
                pipeline(
                        List.of(warning),
                        List.of(),
                        List.of(new Rejected(), (ctx, logs) -> fail("later stage must not run")));
        var b =
                assertThrows(
                        BuildException.class,
                        () -> build.build(context("build"), LogAggregator.empty()));
        assertEquals(
                List.of("W_FIXTURE", "E_SEM_FIXTURE"),
                b.getDiagnostics().stream().map(BuildingIssue::getCode).toList());
        assertEquals("Rejected", b.getFailedStage());
    }

    @Test
    void technicalFailureMustNotBecomeAnEmptyAnalysis() {
        var cause = new IllegalStateException("technical fixture");
        var pipeline =
                pipeline(
                        List.of((ctx, logs) -> {
                            throw cause;
                        }),
                        List.of(),
                        List.of());
        var failure =
                assertThrows(
                        BuildException.class,
                        () -> pipeline.analyze(context("technical"), LogAggregator.empty()));
        assertTrue(failure.hasDiagnosticPayload());
        assertSame(cause, failure.getCause());
        assertEquals(
                "COMPILER_STAGE_OPERATION_FAILURE", failure.getDiagnostics().getFirst().getCode());
        assertEquals(
                FailureKind.UNKNOWN,
                failure.getDiagnostics().getFirst().getContext().failureKind());
    }

    private BuilderPipelineService pipeline(
            List<PipelineStage> a, List<PipelineStage> c, List<PipelineStage> b) {
        return new BuilderPipelineService(a, c, b);
    }

    private BuilderPipelineContext context(String root) {
        var ctx = BuilderPipelineContext.fromConfig(new BuilderPipelineConfig(false, "."));
        ctx.resolvedWorkspace =
                new ResolvedWorkspace(new ProjectId(0), null, 1, AppMode.Game, null, null);
        var files = new FileTable(1);
        files.register(
                new SourceHandle(
                        new ProjectId(0),
                        Path.of("main.pbs"),
                        Path.of("/" + root + "/main.pbs"),
                        0,
                        0,
                        path ->
                                () -> {
                                    throw new AssertionError("snapshot must not read source");
                                }));
        ctx.fileTable = files;
        return ctx;
    }

    private static class Rejected implements PipelineStage {
        public BuildingIssueSink run(BuilderPipelineContext ctx, LogAggregator logs) {
            return BuildingIssueSink.empty()
                    .report(b ->
                            b.error(true)
                                    .code("E_SEM_FIXTURE")
                                    .phase("static-semantics")
                                    .message("rejected fixture")
                                    .fileId(0)
                                    .start(0)
                                    .end(1)
                                    .context(
                                            DiagnosticContext.unknown()
                                                    .withFailureKind(
                                                            FailureKind.PROGRAM_REJECTION)));
        }
    }
}
