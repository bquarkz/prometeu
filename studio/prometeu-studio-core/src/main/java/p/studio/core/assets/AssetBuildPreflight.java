package p.studio.core.assets;

import p.studio.api.assets.AssetBudgets;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectReference;

/** The shipper and managed launch adapters consume the same qualified asset budget contract. */
public interface AssetBuildPreflight {
    AssetBudgets.Snapshot inspect(ProjectReference project);

    default AssetBudgets.Snapshot inspect(
            ProjectReference project, ProjectLocalStudioSetup effectiveSetup) {
        return inspect(project);
    }
}
