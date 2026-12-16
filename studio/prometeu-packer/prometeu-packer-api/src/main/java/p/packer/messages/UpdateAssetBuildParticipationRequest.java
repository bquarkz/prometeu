package p.packer.messages;

import java.util.Objects;

public record UpdateAssetBuildParticipationRequest(
        PackerProjectContext project,
        AssetReference assetReference,
        boolean includedInBuild) {

    public UpdateAssetBuildParticipationRequest {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(assetReference, "assetReference");
    }
}
