package p.studio.core.assets;

import java.util.List;
import java.util.Objects;
import p.packer.PackerWorkspaceService;
import p.packer.messages.ListAssetsRequest;
import p.studio.api.assets.AssetBuildParticipation;
import p.studio.api.assets.AssetCatalog;
import p.studio.api.assets.AssetFamily;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.AssetRegistrationState;
import p.studio.api.assets.AssetSummary;
import p.studio.api.project.ProjectReference;

public final class PackerAssetCatalog implements AssetCatalog {
    private p.studio.api.automation.ProjectAccess access =
            new p.studio.core.project.ProjectAccessRegistry();

    public PackerAssetCatalog(
            PackerWorkspaceService packer, p.studio.api.automation.ProjectAccess access) {
        this(packer);
        this.access = java.util.Objects.requireNonNull(access);
    }

    private final PackerWorkspaceService packer;

    public PackerAssetCatalog(PackerWorkspaceService packer) {
        this.packer = Objects.requireNonNull(packer, "packer");
    }

    @Override
    public List<AssetSummary> list(ProjectReference projectReference, boolean deepSync) {
        try (p.studio.api.automation.ManualLease accessLease =
                deepSync ? access.enterManual(projectReference.rootPath()) : () -> {}) {
            final var context =
                    new p.packer.messages.PackerProjectContext(
                            projectReference.name(), projectReference.rootPath());
            return packer
                    .listAssets(new ListAssetsRequest(context, deepSync, true))
                    .assets()
                    .stream()
                    .map(summary ->
                            new AssetSummary(
                                    AssetReference.of(summary.assetReference().value()),
                                    summary.identity().assetName(),
                                    AssetRegistrationState.valueOf(summary.state().name()),
                                    AssetBuildParticipation.valueOf(
                                            summary.buildParticipation().name()),
                                    summary.identity().assetId(),
                                    AssetFamily.valueOf(summary.assetFamily().name()),
                                    summary.identity().assetRoot(),
                                    summary.preloadEnabled(),
                                    summary.hasDiagnostics(),
                                    summary.identity().assetUuid()))
                    .toList();
        }
    }
}
