package p.studio.api.assets.workspace;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.studio.api.assets.AssetConfigurationField;
import p.studio.api.assets.AssetDiagnostic;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialMetadata;
import p.studio.api.assets.metadata.AssetStudioSceneBankMetadata;

public record AssetWorkspaceAssetDetails(
        AssetWorkspaceAssetSummary summary,
        List<AssetWorkspaceAssetAction> actions,
        String outputFormat,
        String outputCodec,
        List<String> availableOutputCodecs,
        Map<String, List<AssetConfigurationField>> codecConfigurationFieldsByCodec,
        List<AssetConfigurationField> metadataFields,
        Map<String, Object> outputPipeline,
        AssetWorkspaceBankCompositionDetails bankComposition,
        List<Map<String, Object>> pipelinePalettes,
        AssetStudioGlyphMaterialMetadata glyphMaterialMetadata,
        AssetStudioSceneBankMetadata sceneBankMetadata,
        AssetWorkspaceSceneBankValidation sceneBankValidation,
        List<AssetDiagnostic> diagnostics) {

    public AssetWorkspaceAssetDetails {
        Objects.requireNonNull(summary, "summary");
        actions = List.copyOf(Objects.requireNonNull(actions, "actions"));
        outputFormat = Objects.requireNonNullElse(outputFormat, "UNKNOWN");
        outputCodec = Objects.requireNonNullElse(outputCodec, "UNKNOWN");
        availableOutputCodecs =
                List.copyOf(Objects.requireNonNull(availableOutputCodecs, "availableOutputCodecs"));
        codecConfigurationFieldsByCodec =
                Map.copyOf(
                        Objects.requireNonNull(
                                codecConfigurationFieldsByCodec,
                                "codecConfigurationFieldsByCodec"));
        metadataFields = List.copyOf(Objects.requireNonNull(metadataFields, "metadataFields"));
        outputPipeline = Map.copyOf(Objects.requireNonNull(outputPipeline, "outputPipeline"));
        bankComposition = Objects.requireNonNull(bankComposition, "bankComposition");
        pipelinePalettes =
                List.copyOf(Objects.requireNonNull(pipelinePalettes, "pipelinePalettes"));
        sceneBankValidation =
                Objects.requireNonNullElse(
                        sceneBankValidation, AssetWorkspaceSceneBankValidation.NOT_APPLICABLE);
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    public AssetWorkspaceAssetDetails withBankComposition(
            AssetWorkspaceBankCompositionDetails bankComposition) {
        return new AssetWorkspaceAssetDetails(
                summary,
                actions,
                outputFormat,
                outputCodec,
                availableOutputCodecs,
                codecConfigurationFieldsByCodec,
                metadataFields,
                outputPipeline,
                bankComposition,
                pipelinePalettes,
                glyphMaterialMetadata,
                sceneBankMetadata,
                sceneBankValidation,
                diagnostics);
    }

    public AssetWorkspaceAssetDetails withGlyphMaterialMetadata(
            AssetStudioGlyphMaterialMetadata glyphMaterialMetadata) {
        return new AssetWorkspaceAssetDetails(
                summary,
                actions,
                outputFormat,
                outputCodec,
                availableOutputCodecs,
                codecConfigurationFieldsByCodec,
                metadataFields,
                outputPipeline,
                bankComposition,
                pipelinePalettes,
                glyphMaterialMetadata,
                sceneBankMetadata,
                sceneBankValidation,
                diagnostics);
    }

    public AssetWorkspaceAssetDetails withSceneBankMetadata(
            AssetStudioSceneBankMetadata sceneBankMetadata) {
        return new AssetWorkspaceAssetDetails(
                summary,
                actions,
                outputFormat,
                outputCodec,
                availableOutputCodecs,
                codecConfigurationFieldsByCodec,
                metadataFields,
                outputPipeline,
                bankComposition,
                pipelinePalettes,
                glyphMaterialMetadata,
                sceneBankMetadata,
                sceneBankValidation,
                diagnostics);
    }
}
