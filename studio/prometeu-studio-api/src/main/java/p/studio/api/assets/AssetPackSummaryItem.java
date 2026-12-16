package p.studio.api.assets;

import java.util.Map;

public record AssetPackSummaryItem(
        int assetId,
        String assetName,
        AssetFamily assetFamily,
        int artifactCount,
        Map<String, String> outputMetadata,
        Map<String, Object> outputPipeline) {
}
