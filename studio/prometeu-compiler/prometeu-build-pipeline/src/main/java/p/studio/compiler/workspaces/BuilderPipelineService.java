package p.studio.compiler.workspaces;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import p.studio.compiler.exceptions.BuildException;
import p.studio.compiler.messages.BuildingIssue;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.AnalysisSnapshot;
import p.studio.compiler.models.BuildResult;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.CompileResult;
import p.studio.compiler.source.diagnostics.DiagnosticContext;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.source.diagnostics.SourceReference;
import p.studio.compiler.workspaces.stages.*;
import p.studio.utilities.logs.LogAggregator;
import p.studio.utilities.structures.ReadOnlyCollection;

@Slf4j
public class BuilderPipelineService {
    public static final BuilderPipelineService INSTANCE;

    static {
        final var analyses =
                List.<PipelineStage>of(
                        new ResolveDepsPipelineStage(),
                        new LoadSourcesPipelineStage(),
                        new FrontendPhasePipelineStage(),
                        new AssembleLifecyclePipelineStage());

        final var compile = List.<PipelineStage>of();

        final var build = List.<PipelineStage>of(new WriteBytecodeArtifactPipelineStage());

        INSTANCE = new BuilderPipelineService(analyses, compile, build, false);
    }

    private final List<PipelineStage> analyses;
    private final List<PipelineStage> compile;
    private final List<PipelineStage> build;
    private final boolean backendConfigured;

    BuilderPipelineService(
            final List<PipelineStage> analyses,
            final List<PipelineStage> compile,
            final List<PipelineStage> build) {
        this(analyses, compile, build, true);
    }

    private BuilderPipelineService(
            List<PipelineStage> analyses,
            List<PipelineStage> compile,
            List<PipelineStage> build,
            boolean backendConfigured) {
        this.analyses = analyses;
        this.compile = compile;
        this.build = build;
        this.backendConfigured = backendConfigured;
    }

    /** Return a pipeline using the supplied backend after the normal analysis stages. */
    public BuilderPipelineService withBackend(PipelineStage backend) {
        return withBackend(List.of(Objects.requireNonNull(backend)));
    }

    /** Return a pipeline using the supplied backend stages in order. */
    public BuilderPipelineService withBackend(List<PipelineStage> backend) {
        var stages = List.copyOf(backend);
        if (stages.isEmpty())
            throw new IllegalArgumentException("Backend stages must not be empty");
        return new BuilderPipelineService(analyses, stages, build);
    }

    public AnalysisSnapshot analyze(final BuilderPipelineContext ctx, final LogAggregator logs) {
        final var diagnostics = run(ctx, logs, analyses, new ArrayList<>(), false);
        return new AnalysisSnapshot(
                ctx.resolvedWorkspace.frontendSpec(),
                diagnostics,
                ctx.resolvedWorkspace,
                ctx.fileTable,
                ctx.irBackend);
    }

    public CompileResult compile(final BuilderPipelineContext ctx, final LogAggregator logs) {
        if (!backendConfigured) {
            throw new IllegalStateException(
                    "A backend must be explicitly configured before compilation");
        }
        final var analysisSnapshot = this.analyze(ctx, logs);
        if (hasErrors(analysisSnapshot.diagnostics())) {
            var stage =
                    analysisSnapshot.diagnostics().stream()
                            .filter(BuildingIssue::isError)
                            .map(issue -> issue.getContext().stageId())
                            .filter(Objects::nonNull)
                            .findFirst()
                            .orElse("analyze");
            throw failure(
                    "issues found on pipeline stage: analyze",
                    null,
                    analysisSnapshot.diagnostics(),
                    stage,
                    ctx);
        }
        final var diagnostics =
                run(ctx, logs, compile, new ArrayList<>(analysisSnapshot.diagnostics()), true);
        return new CompileResult(analysisSnapshot, diagnostics, ctx.bytecodeBytes);
    }

    public BuildResult build(final BuilderPipelineContext ctx, final LogAggregator logs) {
        final var compileResult = this.compile(ctx, logs);
        final var diagnostics =
                run(ctx, logs, build, new ArrayList<>(compileResult.diagnostics()), true);
        return new BuildResult(compileResult, diagnostics, ctx.bytecodeArtifactPath);
    }

    private List<BuildingIssue> run(
            final BuilderPipelineContext ctx,
            final LogAggregator logs,
            final List<PipelineStage> stages,
            final List<BuildingIssue> diagnostics,
            final boolean failFast) {
        for (final var builderPipelineStage : stages) {
            final BuildingIssueSink issues;
            var stage = builderPipelineStage.getClass().getSimpleName();
            try {
                issues = builderPipelineStage.run(ctx, logs);
            } catch (RuntimeException exception) {
                if (exception instanceof BuildException build && build.hasDiagnosticPayload()) {
                    diagnostics.addAll(build.getDiagnostics());
                } else {
                    // The boundary knows an operation failed, but does not guess its cause from
                    // exception text.
                    diagnostics.add(
                            BuildingIssue.builder()
                                    .error(true)
                                    .code("COMPILER_STAGE_OPERATION_FAILURE")
                                    .phase(stage)
                                    .message(exception.getMessage())
                                    .exception(exception)
                                    .context(
                                            DiagnosticContext.unknown()
                                                    .withStage(stage)
                                                    .withFailureKind(FailureKind.UNKNOWN))
                                    .build());
                }
                throw failure(
                        "pipeline operation failed on stage: " + stage,
                        exception,
                        diagnostics,
                        stage,
                        ctx);
            }
            for (var issue : issues.asCollection()) {
                diagnostics.add(
                        issue.getContext().stageId() == null
                                ? issue.toBuilder()
                                        .context(issue.getContext().withStage(stage))
                                        .build()
                                : issue);
            }
            printIssues(issues, logs);
            if (issues.hasErrors()) {
                if (failFast) {
                    throw failure(
                            "issues found on pipeline stage: " + stage,
                            null,
                            diagnostics,
                            stage,
                            ctx);
                }
                return List.copyOf(diagnostics);
            }
        }
        // logs.using(log).info("builder pipeline stage group completed successfully");
        return List.copyOf(diagnostics);
    }

    private BuildException failure(
            String message,
            Throwable cause,
            List<BuildingIssue> diagnostics,
            String stage,
            BuilderPipelineContext ctx) {
        return new BuildException(
                message, cause, diagnostics, stage, SourceReference.snapshot(ctx.fileTable));
    }

    private boolean hasErrors(final List<BuildingIssue> diagnostics) {
        for (final var diagnostic : diagnostics) {
            if (diagnostic.isError()) {
                return true;
            }
        }
        return false;
    }

    private void printIssues(
            final ReadOnlyCollection<BuildingIssue> issues, final LogAggregator logs) {
        if (ReadOnlyCollection.isEmpty(issues)) {
            return;
        }
        for (final var issue : issues) {
            issue.print(logs);
        }
    }
}
