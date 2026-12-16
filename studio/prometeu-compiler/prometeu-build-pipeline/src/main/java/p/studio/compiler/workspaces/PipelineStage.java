package p.studio.compiler.workspaces;

import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.BuilderPipelineContext;
import p.studio.utilities.logs.LogAggregator;

public interface PipelineStage {
    BuildingIssueSink run(BuilderPipelineContext ctx, LogAggregator logs);
}
