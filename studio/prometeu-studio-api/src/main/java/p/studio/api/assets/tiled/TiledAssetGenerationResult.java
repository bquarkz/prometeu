package p.studio.api.assets.tiled;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import p.studio.api.assets.metadata.AssetStudioSceneLayerBinding;

public record TiledAssetGenerationResult(
        boolean success,
        String message,
        List<AssetStudioSceneLayerBinding> updatedBindings,
        List<Path> writtenFiles) {

    public TiledAssetGenerationResult {
        message = Objects.requireNonNullElse(message, "");
        writtenFiles = List.copyOf(Objects.requireNonNullElse(writtenFiles, List.of()));
    }
}
