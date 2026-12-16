package p.studio.api.assets;

import java.nio.file.Path;
import java.util.Objects;

public record AssetMutationResult(
        AssetOperationStatus status,
        String summary,
        AssetReference assetReference,
        Path assetRoot,
        Path manifestPath) {

    public AssetMutationResult {
        Objects.requireNonNull(status, "status");
        summary = Objects.requireNonNullElse(summary, "").trim();
        assetRoot = assetRoot == null ? null : assetRoot.toAbsolutePath().normalize();
        manifestPath = manifestPath == null ? null : manifestPath.toAbsolutePath().normalize();
    }

    public boolean successful() {
        return status == AssetOperationStatus.SUCCESS;
    }
}
