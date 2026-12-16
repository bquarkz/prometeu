package p.studio.api.assets;

import p.studio.api.project.ProjectReference;

import java.util.List;

public interface AssetCatalog {
    List<AssetSummary> list(ProjectReference projectReference, boolean deepSync);
}
