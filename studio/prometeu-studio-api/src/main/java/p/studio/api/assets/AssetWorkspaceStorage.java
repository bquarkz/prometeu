package p.studio.api.assets;

import p.studio.api.project.ProjectReference;

import java.nio.file.Path;

public interface AssetWorkspaceStorage {
    Path assetsRoot(ProjectReference projectReference);

    AssetWorkspacePreparation prepare(ProjectReference projectReference);

    boolean assetManifestExists(ProjectReference projectReference, String relativeAssetRoot);
}
