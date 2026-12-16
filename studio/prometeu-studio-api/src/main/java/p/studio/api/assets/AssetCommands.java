package p.studio.api.assets;

import p.studio.api.project.ProjectReference;

import java.util.List;
import java.util.Map;

public interface AssetCommands {
    AssetMutationResult create(
            ProjectReference project,
            String assetRoot,
            String assetName,
            AssetFamily assetFamily,
            String outputFormat,
            String outputCodec,
            boolean preloadEnabled);

    AssetMutationResult move(ProjectReference project, AssetReference assetReference, String targetRoot);

    AssetMutationResult register(ProjectReference project, AssetReference assetReference);

    AssetMutationResult delete(ProjectReference project, AssetReference assetReference);

    AssetMutationResult updateBuildParticipation(
            ProjectReference project,
            AssetReference assetReference,
            boolean includeInBuild);

    AssetUpdateResult updateContract(
            ProjectReference project,
            AssetReference assetReference,
            boolean preload,
            String outputCodec,
            Map<String, String> codecFieldValues,
            Map<String, String> metadataFieldValues);

    AssetUpdateResult applyBankComposition(
            ProjectReference project,
            AssetReference assetReference,
            List<String> selectedPaths);

    AssetUpdateResult applyPaletteOverhauling(
            ProjectReference project,
            AssetReference assetReference,
            List<Map<String, Object>> selectedPalettes);
}
