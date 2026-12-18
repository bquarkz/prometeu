package p.studio.api.assets;

import java.nio.file.Path;
import p.studio.api.project.ProjectReference;

public interface AssetWorkspaceStorage {
    Path assetsRoot(ProjectReference projectReference);

    AssetWorkspacePreparation prepare(ProjectReference projectReference);

    boolean assetManifestExists(ProjectReference projectReference, String relativeAssetRoot);
}
