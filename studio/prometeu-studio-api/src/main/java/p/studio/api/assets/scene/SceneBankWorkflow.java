package p.studio.api.assets.scene;

import p.studio.api.assets.workspace.AssetWorkspaceAssetDetails;
import p.studio.api.project.ProjectReference;

public interface SceneBankWorkflow {
    SceneBankWorkflowResult inspect(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details);

    SceneBankWorkflowResult validate(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details);

    SceneBankWorkflowResult accept(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details);

    SceneBankWorkflowResult inspectLayer(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details, int layerIndex);

    SceneBankWorkflowResult validateLayer(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details, int layerIndex);

    SceneBankWorkflowResult acceptLayer(
            ProjectReference projectReference, AssetWorkspaceAssetDetails details, int layerIndex);
}
