package p.studio.compiler.workspaces.stages;

import lombok.extern.slf4j.Slf4j;
import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.messages.FrontendPhaseContext;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.compiler.source.diagnostics.DiagnosticSink;
import p.studio.compiler.source.diagnostics.FailureKind;
import p.studio.compiler.workspaces.AssetSurfaceContextLoader;
import p.studio.compiler.workspaces.PipelineStage;
import p.studio.utilities.logs.LogAggregator;

@Slf4j
public class FrontendPhasePipelineStage implements PipelineStage {

    @Override
    public BuildingIssueSink run(final BuilderPipelineContext ctx, final LogAggregator logs) {
        final var provider = ctx.resolvedWorkspace.frontendProvider();
        final var projectTable = ctx.resolvedWorkspace.graph().projectTable();
        final var fileTable = ctx.fileTable;
        final var issues = BuildingIssueSink.empty();
        ctx.assetSurface = null;
        try {
            var loader = new AssetSurfaceContextLoader(ctx.glyphBankLayoutSource);
            ctx.assetSurface =
                    ctx.capturedScenes == null
                            ? loader.load(
                                    ctx.resolvedWorkspace.mainProject().getRootPath(),
                                    provider,
                                    ctx.scenePlay,
                                    ctx.allowIncompleteAuthoring)
                            : loader.load(
                                    ctx.resolvedWorkspace.mainProject().getRootPath(),
                                    provider,
                                    ctx.scenePlay,
                                    ctx.allowIncompleteAuthoring,
                                    ctx.capturedScenes);
            if (ctx.experimentalNativeScene)
                ctx.assetSurface = ctx.assetSurface.withExperimentalNativeScene();
        } catch (IllegalArgumentException | IllegalStateException failure) {
            issues.report(builder ->
                    builder.error(true)
                            .phase("frontend")
                            .code(
                                    failure
                                                    instanceof
                                                    AssetSurfaceContextLoader.AssetReadException
                                                            asset
                                            ? asset.code()
                                            : "E_ANIMATION_SURFACE")
                            .message(failure.getMessage()));
            return issues;
        }
        final var frontendPhaseContext =
                new FrontendPhaseContext(
                        projectTable,
                        fileTable,
                        ctx.resolvedWorkspace.stack(),
                        ctx.resolvedWorkspace.stdlib(),
                        ctx.resolvedWorkspace.target(),
                        p.studio.compiler.messages.HostAdmissionContext.permissiveDefault(),
                        ctx.assetSurface,
                        ctx.resolvedWorkspace.buildTargetId(),
                        ctx.resolvedWorkspace.mainProject().getEntrypoint());
        final var diagnostics = DiagnosticSink.empty();
        ctx.irBackend =
                provider.compiler().compile(frontendPhaseContext, diagnostics, logs, issues);
        if (!diagnostics.hasErrors() && !issues.hasErrors() && ctx.irBackend != null) {
            var encoded = new java.util.HashSet<Integer>();
            ctx.irBackend.getRomAssets().forEach(asset -> encoded.add(asset.assetId()));
            for (var asset : ctx.assetSurface.assets()) {
                if (asset.romModel() != null && !encoded.contains(asset.assetId())) {
                    issues.report(builder ->
                            builder.error(true)
                                    .phase("frontend")
                                    .code("E_ROM_ASSET_MODEL")
                                    .message(
                                            "Unresolved ROM model "
                                                    + asset.romModel()
                                                    + " for "
                                                    + asset.address()));
                }
            }
        }
        adaptDiagnostics(diagnostics, issues);
        if (!issues.hasErrors()) logs.using(log).debug("Frontend phase completed successfully!");
        return issues;
    }

    void adaptDiagnostics(final DiagnosticSink diagnostics, final BuildingIssueSink issues) {
        for (final var diagnostic : diagnostics) {
            var context = diagnostic.getContext().withStage("FrontendPhasePipelineStage");
            if (diagnostic.getSeverity().isError()
                    && context.failureKind() == FailureKind.UNKNOWN) {
                context = context.withFailureKind(FailureKind.PROGRAM_REJECTION);
            }
            issues.add(
                    p.studio.compiler.messages.BuildingIssue.fromDiagnostic(diagnostic).toBuilder()
                            .context(context)
                            .build());
        }
    }
}
