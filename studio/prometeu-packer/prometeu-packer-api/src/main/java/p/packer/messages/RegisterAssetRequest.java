package p.packer.messages;

import java.util.Objects;

public record RegisterAssetRequest(
        PackerProjectContext project,
        AssetReference assetReference) {

    public RegisterAssetRequest {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(assetReference, "assetReference");
    }
}
