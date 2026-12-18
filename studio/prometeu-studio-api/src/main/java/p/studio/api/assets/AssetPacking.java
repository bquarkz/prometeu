package p.studio.api.assets;

import p.studio.api.operation.OperationHandle;
import p.studio.api.project.ProjectReference;

public interface AssetPacking {
    OperationHandle<AssetSyncResult> deepSync(ProjectReference project);

    OperationHandle<AssetPackSummary> summarize(ProjectReference project);

    OperationHandle<AssetPackValidation> validate(ProjectReference project);

    OperationHandle<AssetPackExecution> pack(ProjectReference project);
}
