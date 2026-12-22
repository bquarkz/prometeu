package p.studio.api.assets;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** Source references affected by an asset address change. */
public interface AssetSourceOperations {
    CompletionStage<AssetSourceRelocation> relocateAsset(
            int assetId, String newAddress, BooleanSupplier cancelled);

    static AssetSourceOperations unavailable() {
        return (assetId, newAddress, cancelled) ->
                CompletableFuture.completedFuture(
                        new AssetSourceRelocation(
                                AssetSourceStatus.UNSUPPORTED,
                                "Asset relocation is unavailable",
                                null,
                                List.of()));
    }
}
