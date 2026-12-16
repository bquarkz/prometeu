package p.studio.api.assets;

import p.studio.api.project.ProjectReference;

public interface AssetDetails {
    AssetDetailsSnapshot get(ProjectReference project, AssetReference assetReference);
}
