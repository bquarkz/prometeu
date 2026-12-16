package p.studio.api.assets;

import p.studio.api.project.ProjectReference;
import p.studio.api.operation.OperationHandle;

public interface AssetPacking {
    OperationHandle<AssetSyncResult> deepSync(ProjectReference project);

    OperationHandle<AssetPackSummary> summarize(ProjectReference project);

    OperationHandle<AssetPackValidation> validate(ProjectReference project);

    OperationHandle<AssetPackExecution> pack(ProjectReference project);
}
