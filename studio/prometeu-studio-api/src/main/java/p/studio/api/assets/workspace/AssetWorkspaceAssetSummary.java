package p.studio.api.assets.workspace;

import java.nio.file.Path;
import java.util.Objects;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;

public record AssetWorkspaceAssetSummary(
        AssetReference assetReference,
        String assetName,
        AssetWorkspaceAssetState state,
        AssetWorkspaceBuildParticipation buildParticipation,
        Integer assetId,
        AssetFamily assetFamily,
        AssetStudioGlyphSpecialization glyphSpecialization,
        Path assetRoot,
        boolean preload,
        boolean hasDiagnostics,
        String assetUuid) {

    public AssetWorkspaceAssetSummary(
            AssetReference assetReference,
            String assetName,
            AssetWorkspaceAssetState state,
            AssetWorkspaceBuildParticipation buildParticipation,
            Integer assetId,
            AssetFamily assetFamily,
            AssetStudioGlyphSpecialization glyphSpecialization,
            Path assetRoot,
            boolean preload,
            boolean hasDiagnostics) {
        this(
                assetReference,
                assetName,
                state,
                buildParticipation,
                assetId,
                assetFamily,
                glyphSpecialization,
                assetRoot,
                preload,
                hasDiagnostics,
                null);
    }

    public AssetWorkspaceAssetSummary {
        Objects.requireNonNull(assetReference, "assetReference");
        assetName = Objects.requireNonNull(assetName, "assetName").trim();
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(buildParticipation, "buildParticipation");
        assetFamily = Objects.requireNonNullElse(assetFamily, AssetFamily.UNKNOWN);
        glyphSpecialization =
                Objects.requireNonNullElse(
                        glyphSpecialization, AssetStudioGlyphSpecialization.NONE);
        assetRoot = Objects.requireNonNull(assetRoot, "assetRoot").toAbsolutePath().normalize();
        if (assetName.isBlank()) {
            throw new IllegalArgumentException("assetName must not be blank");
        }
        if (state == AssetWorkspaceAssetState.REGISTERED && assetId == null) {
            throw new IllegalArgumentException("registered asset must expose assetId");
        }
        if (state == AssetWorkspaceAssetState.UNREGISTERED
                && buildParticipation != AssetWorkspaceBuildParticipation.EXCLUDED) {
            throw new IllegalArgumentException(
                    "unregistered asset must stay excluded from build participation");
        }
    }
}
