package p.studio.api.assets;

import java.util.List;

/** Provides the asset creation choices owned by the configured packing provider. */
public interface AssetCreationCatalog {
    List<AssetFamily> supportedFamilies();

    List<String> supportedFormats(AssetFamily family);

    List<String> availableCodecs(String outputFormat);

    boolean supports(String outputFormat, String outputCodec);
}
