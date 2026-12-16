package p.studio.api.assets.metadata;

import p.studio.api.assets.AssetFamily;

import java.nio.file.Path;

public interface AssetMetadataService {
    record ScenePalette(String id, String name, boolean published) {}

    java.util.List<ScenePalette> scenePalettes(Path glyphBankRoot);

    AssetStudioMetadataSnapshot read(Path assetRoot, AssetFamily assetFamily);

    AssetMetadataWriteResult writeSceneBankMetadata(Path assetRoot, AssetStudioSceneBankMetadata metadata);

    AssetMetadataWriteResult writeGlyphSpecialization(Path assetRoot, AssetStudioGlyphSpecialization specialization);

    AssetMetadataWriteResult writeGlyphMaterialMetadata(Path assetRoot, AssetStudioGlyphMaterialMetadata metadata);
}
