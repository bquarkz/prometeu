package p.studio.api.assets.metadata;

import java.nio.file.Path;
import java.util.List;
import p.studio.api.assets.AssetFamily;

public interface AssetMetadataService {
    record ScenePalette(String id, String name, boolean published) {}

    List<ScenePalette> scenePalettes(Path glyphBankRoot);

    AssetStudioMetadataSnapshot read(Path assetRoot, AssetFamily assetFamily);

    AssetMetadataWriteResult writeSceneBankMetadata(
            Path assetRoot, AssetStudioSceneBankMetadata metadata);

    AssetMetadataWriteResult writeGlyphSpecialization(
            Path assetRoot, AssetStudioGlyphSpecialization specialization);

    AssetMetadataWriteResult writeGlyphMaterialMetadata(
            Path assetRoot, AssetStudioGlyphMaterialMetadata metadata);
}
