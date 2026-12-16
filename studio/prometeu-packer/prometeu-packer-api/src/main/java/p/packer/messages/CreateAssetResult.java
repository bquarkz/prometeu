package p.packer.messages;

import java.nio.file.Path;

public record CreateAssetResult(
        PackerOperationStatus status,
        String summary,
        AssetReference assetReference,
        Path assetRoot,
        Path manifestPath) {
}
