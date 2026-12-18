package p.studio.core.assets;

import java.util.Arrays;
import java.util.List;
import p.packer.messages.assets.AssetFamilyCatalog;
import p.packer.messages.assets.OutputCodecCatalog;
import p.packer.messages.assets.OutputFormatCatalog;
import p.studio.api.assets.AssetCreationCatalog;
import p.studio.api.assets.AssetFamily;

public final class PackerAssetCreationCatalog implements AssetCreationCatalog {
    @Override
    public List<AssetFamily> supportedFamilies() {
        return Arrays.stream(AssetFamily.values())
                .filter(family -> family != AssetFamily.UNKNOWN && family != AssetFamily.ROM)
                .filter(family ->
                        AssetFamilyCatalog.fromManifestType(family.manifestType())
                                != AssetFamilyCatalog.UNKNOWN)
                .toList();
    }

    @Override
    public List<String> supportedFormats(AssetFamily family) {
        if (family == null || family == AssetFamily.UNKNOWN) {
            return List.of();
        }
        return OutputFormatCatalog.supportedFor(AssetFamilyCatalog.valueOf(family.name())).stream()
                .map(Enum::name)
                .toList();
    }

    @Override
    public List<String> availableCodecs(String outputFormat) {
        final OutputFormatCatalog format = format(outputFormat);
        return format == null
                ? List.of()
                : format.availableCodecs().stream().map(Enum::name).toList();
    }

    @Override
    public boolean supports(String outputFormat, String outputCodec) {
        final OutputFormatCatalog format = format(outputFormat);
        final OutputCodecCatalog codec = codec(outputCodec);
        return format != null && codec != null && format.supports(codec);
    }

    private OutputFormatCatalog format(String value) {
        try {
            return OutputFormatCatalog.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException ignored) {
            return null;
        }
    }

    private OutputCodecCatalog codec(String value) {
        try {
            return OutputCodecCatalog.valueOf(value);
        } catch (IllegalArgumentException | NullPointerException ignored) {
            return null;
        }
    }
}
