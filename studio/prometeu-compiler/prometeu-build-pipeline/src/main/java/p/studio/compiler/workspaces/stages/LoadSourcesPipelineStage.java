package p.studio.compiler.workspaces.stages;

import lombok.extern.slf4j.Slf4j;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.models.SourceHandle;
import p.studio.compiler.source.identifiers.ProjectId;
import p.studio.compiler.workspaces.PipelineStage;
import p.studio.utilities.logs.LogAggregator;

@Slf4j
public class LoadSourcesPipelineStage implements PipelineStage {

    @Override
    public BuildingIssueSink run(final BuilderPipelineContext ctx, final LogAggregator logs) {
        final var issues = BuildingIssueSink.empty();
        ctx.resolvedWorkspace
                .stack()
                .topologicalOrder
                .forEach(pId -> visitProjectSources(pId, ctx, logs, issues));
        return issues;
    }

    private static void visitProjectSources(
            final ProjectId pId,
            final BuilderPipelineContext ctx,
            final LogAggregator logs,
            final BuildingIssueSink issues) {
        final var project = ctx.resolvedWorkspace.graph().projectTable().get(pId);
        logs.using(log).debug("Project [ " + project.getName() + " ] source loading...");

        final var selected =
                ProjectSourceSelector.select(
                        project,
                        ctx.resolvedWorkspace.frontendSpec(),
                        () -> {},
                        root -> logs.using(log).debug("Walking source root [ " + root + " ]"));
        selected.diagnostics().forEach(issues::add);
        for (final var file : selected.files()) {
            final var location = file.location();
            ctx.fileTable.register(
                    new SourceHandle(
                            pId,
                            location.originalRelativePath(),
                            location.canonicalPath(),
                            file.size(),
                            file.lastModifiedMillis(),
                            ctx.sourceProviderFactory));
        }
    }
}
