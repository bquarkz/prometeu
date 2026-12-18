package p.studio.compiler.models;

import p.studio.AppMode;
import p.studio.compiler.services.FrontendProvider;
import p.studio.compiler.source.identifiers.ProjectId;

public record ResolvedWorkspace(
        ProjectId mainProjectId,
        FrontendProvider frontendProvider,
        int stdlib,
        AppMode target,
        WorkspaceGraph graph,
        BuildStack stack) {
    public FrontendSpec frontendSpec() {
        return frontendProvider == null ? null : frontendProvider.specification();
    }

    public ProjectDescriptor mainProject() {
        return graph.projectDescriptor(mainProjectId);
    }

    public String buildTargetId() {
        return mainProject().getBuildTargetId();
    }

    public TestTargets.Target testTarget() {
        return mainProject().getTestTarget();
    }
}
