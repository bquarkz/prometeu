package p.studio.app.assets;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.function.Function;
import p.packer.PackerWorkspaceService;
import p.packer.messages.PackerProjectContext;
import p.studio.api.assets.AssetBudgets;
import p.studio.api.project.*;
import p.studio.core.assets.*;

/** One pack-plan snapshot feeds Core policy, UI/MCP queries and build admission. */
public final class AssetBudgetInspection implements AssetBuildPreflight {
    private final PackerWorkspaceService packer;
    private final AssetCapacityProfiles profiles;
    private final Function<ProjectReference, ProjectLocalStudioSetup> setup;

    public AssetBudgetInspection(
            ObjectMapper json,
            PackerWorkspaceService packer,
            Function<ProjectReference, ProjectLocalStudioSetup> setup) {
        this.packer = packer;
        this.profiles = new AssetCapacityProfiles(json);
        this.setup = setup;
    }

    @Override
    public AssetBudgets.Snapshot inspect(ProjectReference project) {
        return inspect(project, setup.apply(project));
    }

    @Override
    public AssetBudgets.Snapshot inspect(
            ProjectReference project, ProjectLocalStudioSetup effectiveSetup) {
        var context = new PackerProjectContext(project.name(), project.rootPath());
        return packer.withProject(
                context,
                () -> {
                    var plan = packer.planPackWorkspace(context);
                    return new AssetBudgetPolicy()
                            .evaluate(
                                    AssetWorkspaceFiles.revision(project.rootPath()),
                                    profiles.select(effectiveSetup),
                                    plan,
                                    plan.diagnostics().stream()
                                            .map(d ->
                                                    AssetBatchDiagnostics.from(
                                                            d,
                                                            project.rootPath(),
                                                            project.rootPath()))
                                            .toList());
                });
    }
}
