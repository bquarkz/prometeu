package p.packer.messages;

import java.util.Objects;

public record GetAssetActionsRequest(
        PackerProjectContext project,
        AssetReference assetReference) {

    public GetAssetActionsRequest {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(assetReference, "assetReference");
    }
}
