package p.packer.models;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.packer.messages.assets.OutputCodecCatalog;
import p.packer.messages.assets.OutputFormatCatalog;

public record PackerAssetDetails(
        PackerAssetSummary summary,
        OutputFormatCatalog outputFormat,
        OutputCodecCatalog outputCodec,
        List<OutputCodecCatalog> availableOutputCodecs,
        Map<OutputCodecCatalog, List<PackerCodecConfigurationField>>
                codecConfigurationFieldsByCodec,
        List<PackerCodecConfigurationField> metadataFields,
        Map<String, Object> outputPipeline,
        PackerBankCompositionDetails bankComposition,
        List<Map<String, Object>> pipelinePalettes,
        List<PackerDiagnostic> diagnostics) {

    public PackerAssetDetails {
        Objects.requireNonNull(summary, "summary");
        outputFormat = Objects.requireNonNullElse(outputFormat, OutputFormatCatalog.UNKNOWN);
        outputCodec = Objects.requireNonNullElse(outputCodec, OutputCodecCatalog.UNKNOWN);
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
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
    }
}
