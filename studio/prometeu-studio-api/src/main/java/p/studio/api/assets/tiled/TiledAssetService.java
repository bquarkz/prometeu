package p.studio.api.assets.tiled;

import p.studio.api.assets.workspace.AssetWorkspaceAssetDetails;
import p.studio.api.project.ProjectReference;

public interface TiledAssetService {
    boolean sceneTmxExists(AssetWorkspaceAssetDetails details);

    TiledAssetGenerationResult exportTilesetTsx(AssetWorkspaceAssetDetails details);

    TiledAssetGenerationResult exportSceneBankTmx(
            ProjectReference projectReference,
            AssetWorkspaceAssetDetails details,
            SceneTmxExportDisposition disposition);

    TiledAssetGenerationResult importSceneBankTmx(
            ProjectReference projectReference,
            AssetWorkspaceAssetDetails details);
}
