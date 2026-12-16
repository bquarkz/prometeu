package p.studio.compiler.workspaces;

import p.studio.compiler.messages.BuildingIssueSink;
import p.studio.compiler.models.DependencyContext;

public interface DependencyPhase {
    BuildingIssueSink run(DependencyContext state);
}
