package p.studio.core.assets;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.packer.PackerWorkspaceService;
import p.packer.messages.*;
import p.packer.messages.assets.AssetFamilyCatalog;
import p.packer.messages.assets.OutputCodecCatalog;
import p.packer.messages.assets.OutputFormatCatalog;
import p.studio.api.assets.*;
import p.studio.api.assets.AssetReference;
import p.studio.api.project.ProjectReference;

public final class PackerAssetCommands implements AssetCommands {
    private p.studio.api.automation.ProjectAccess access =
            new p.studio.core.project.ProjectAccessRegistry();

    public PackerAssetCommands(
            PackerWorkspaceService packer, p.studio.api.automation.ProjectAccess access) {
        this(packer);
        this.access = java.util.Objects.requireNonNull(access);
    }

    private final PackerWorkspaceService packer;

    public PackerAssetCommands(PackerWorkspaceService packer) {
        this.packer = Objects.requireNonNull(packer, "packer");
    }

    @Override
    public AssetMutationResult create(
            ProjectReference project,
            String assetRoot,
            String assetName,
            AssetFamily assetFamily,
            String outputFormat,
            String outputCodec,
            boolean preloadEnabled) {
        try (p.studio.api.automation.ManualLease accessLease =
                access.enterManual(project.rootPath())) {
            final var result =
                    packer.createAsset(
                            new CreateAssetRequest(
                                    context(project),
                                    assetRoot,
                                    assetName,
                                    AssetFamilyCatalog.valueOf(assetFamily.name()),
                                    OutputFormatCatalog.valueOf(outputFormat),
                                    OutputCodecCatalog.valueOf(outputCodec),
                                    preloadEnabled));
            return mutation(
                    result.status(),
                    result.summary(),
                    result.assetReference(),
                    result.assetRoot(),
                    result.manifestPath());
        }
    }

    @Override
    public AssetMutationResult move(
            ProjectReference project, AssetReference assetReference, String targetRoot) {
        try (p.studio.api.automation.ManualLease accessLease =
                access.enterManual(project.rootPath())) {
            final var result =
                    packer.moveAsset(
                            new MoveAssetRequest(
                                    context(project), reference(assetReference), targetRoot));
            return mutation(
                    result.status(),
                    result.summary(),
                    result.assetReference(),
                    result.assetRoot(),
                    result.manifestPath());
        }
    }

    @Override
    public AssetMutationResult register(ProjectReference project, AssetReference assetReference) {
        try (p.studio.api.automation.ManualLease accessLease =
                access.enterManual(project.rootPath())) {
            final var result =
                    packer.registerAsset(
                            new RegisterAssetRequest(context(project), reference(assetReference)));
            return mutation(
                    result.status(),
                    result.summary(),
                    result.assetReference(),
                    result.assetRoot(),
                    result.manifestPath());
        }
    }

    @Override
    public AssetMutationResult delete(ProjectReference project, AssetReference assetReference) {
        try (p.studio.api.automation.ManualLease accessLease =
                access.enterManual(project.rootPath())) {
            final var result =
                    packer.deleteAsset(
                            new DeleteAssetRequest(context(project), reference(assetReference)));
            return mutation(
                    result.status(),
                    result.summary(),
                    reference(assetReference),
                    result.assetRoot(),
                    result.manifestPath());
        }
    }

    @Override
    public AssetMutationResult updateBuildParticipation(
            ProjectReference project, AssetReference assetReference, boolean includeInBuild) {
        try (p.studio.api.automation.ManualLease accessLease =
                access.enterManual(project.rootPath())) {
            final var result =
                    packer.updateAssetBuildParticipation(
                            new UpdateAssetBuildParticipationRequest(
                                    context(project), reference(assetReference), includeInBuild));
            return mutation(result.status(), result.summary(), result.assetReference(), null, null);
        }
    }

    @Override
    public AssetUpdateResult updateContract(
            ProjectReference project,
            AssetReference assetReference,
            boolean preload,
            String outputCodec,
            Map<String, String> codecFieldValues,
            Map<String, String> metadataFieldValues) {
        try (p.studio.api.automation.ManualLease accessLease =
                access.enterManual(project.rootPath())) {
            final var result =
                    packer.updateAssetContract(
                            new UpdateAssetContractRequest(
                                    context(project),
                                    reference(assetReference),
                                    preload,
                                    OutputCodecCatalog.valueOf(outputCodec),
                                    codecFieldValues,
                                    metadataFieldValues));
            return new AssetUpdateResult(result.success(), result.errorMessage());
        }
    }

    @Override
    public AssetUpdateResult applyBankComposition(
            ProjectReference project, AssetReference assetReference, List<String> selectedPaths) {
        try (p.studio.api.automation.ManualLease accessLease =
                access.enterManual(project.rootPath())) {
            final var result =
                    packer.applyBankComposition(
                            new ApplyBankCompositionRequest(
                                    context(project), reference(assetReference), selectedPaths));
            return new AssetUpdateResult(result.success(), result.errorMessage());
        }
    }

    @Override
    public AssetUpdateResult applyPaletteOverhauling(
            ProjectReference project,
            AssetReference assetReference,
            List<Map<String, Object>> selectedPalettes) {
        try (p.studio.api.automation.ManualLease accessLease =
                access.enterManual(project.rootPath())) {
            final var result =
                    packer.applyPaletteOverhauling(
                            new ApplyPaletteOverhaulingRequest(
                                    context(project), reference(assetReference), selectedPalettes));
            return new AssetUpdateResult(result.success(), result.errorMessage());
        }
    }

    private static PackerProjectContext context(ProjectReference project) {
        return new PackerProjectContext(project.name(), project.rootPath());
    }

    private static p.packer.messages.AssetReference reference(AssetReference reference) {
        return p.packer.messages.AssetReference.of(reference.value());
    }

    private static AssetMutationResult mutation(
            PackerOperationStatus status,
            String summary,
            p.packer.messages.AssetReference reference,
            java.nio.file.Path assetRoot,
            java.nio.file.Path manifestPath) {
        return new AssetMutationResult(
                AssetOperationStatus.valueOf(status.name()),
                summary,
                reference == null ? null : AssetReference.of(reference.value()),
                assetRoot,
                manifestPath);
    }
}
