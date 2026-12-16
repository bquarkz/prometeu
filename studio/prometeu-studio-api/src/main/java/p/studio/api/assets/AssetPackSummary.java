package p.studio.api.assets;

import java.util.List;

public record AssetPackSummary(
        AssetOperationStatus status,
        String summary,
        int totalIncludedAssetCount,
        List<AssetPackSummaryItem> assets) {
    public AssetPackSummary {
        assets = List.copyOf(assets);
    }
}
