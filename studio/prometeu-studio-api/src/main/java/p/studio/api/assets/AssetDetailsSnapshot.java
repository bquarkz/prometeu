package p.studio.api.assets;

import java.util.List;
import java.util.Map;

public record AssetDetailsSnapshot(
        AssetSummary summary,
        List<AssetActionAvailability> actions,
        String outputFormat,
        String outputCodec,
        List<String> availableOutputCodecs,
        Map<String, List<AssetConfigurationField>> codecConfigurationFieldsByCodec,
        List<AssetConfigurationField> metadataFields,
        Map<String, Object> outputPipeline,
        AssetBankComposition bankComposition,
        List<Map<String, Object>> pipelinePalettes,
        List<AssetDiagnostic> diagnostics) {
    public AssetDetailsSnapshot {
        actions = List.copyOf(actions);
        availableOutputCodecs = List.copyOf(availableOutputCodecs);
        codecConfigurationFieldsByCodec = Map.copyOf(codecConfigurationFieldsByCodec);
        metadataFields = List.copyOf(metadataFields);
        outputPipeline = Map.copyOf(outputPipeline);
        pipelinePalettes = List.copyOf(pipelinePalettes);
        diagnostics = List.copyOf(diagnostics);
    }
}
