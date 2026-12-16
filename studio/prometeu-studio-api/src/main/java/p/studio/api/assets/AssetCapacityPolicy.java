package p.studio.api.assets;

import java.util.Map;

public interface AssetCapacityPolicy {
    AssetCapacityState evaluate(
            AssetFamily assetFamily,
            int artifactCount,
            Map<String, String> outputMetadata,
            Map<String, Object> outputPipeline,
            long usedBytes);

    int maxArtifactsForGlyphBank(Map<String, String> outputMetadata);
}
