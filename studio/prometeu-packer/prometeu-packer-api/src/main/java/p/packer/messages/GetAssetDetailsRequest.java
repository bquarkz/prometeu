package p.packer.messages;

import java.util.Objects;

public record GetAssetDetailsRequest(
        PackerProjectContext project, AssetReference assetReference, boolean initializeIdentity) {

    public GetAssetDetailsRequest(PackerProjectContext project, AssetReference reference) {
        this(project, reference, true);
    }

    public GetAssetDetailsRequest {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(assetReference, "assetReference");
    }
}
