package p.packer.messages;

import java.util.List;

/** A single bank's build flags and the accompanying editor metadata, committed together. */
public record UpdateGlyphBankSettingsRequest(
        PackerProjectContext project,
        AssetReference bank,
        boolean expectedRegistered,
        boolean expectedIncluded,
        boolean expectedPreload,
        boolean included,
        boolean preload,
        boolean updateSpecialization,
        String specialization,
        List<PublishWorkspaceFilesRequest.Edit> sidecars) {
    public UpdateGlyphBankSettingsRequest(
            PackerProjectContext project,
            AssetReference bank,
            boolean expectedRegistered,
            boolean expectedIncluded,
            boolean expectedPreload,
            boolean included,
            boolean preload,
            List<PublishWorkspaceFilesRequest.Edit> sidecars) {
        this(
                project,
                bank,
                expectedRegistered,
                expectedIncluded,
                expectedPreload,
                included,
                preload,
                false,
                null,
                sidecars);
    }

    public UpdateGlyphBankSettingsRequest {
        sidecars = List.copyOf(sidecars);
    }
}
