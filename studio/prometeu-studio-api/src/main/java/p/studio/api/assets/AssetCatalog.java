package p.studio.api.assets;

import java.util.List;
import p.studio.api.project.ProjectReference;

public interface AssetCatalog {
    List<AssetSummary> list(ProjectReference projectReference, boolean deepSync);
}
