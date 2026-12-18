package p.studio.api.assets.palette;

import java.util.List;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialMetadata;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchema;
import p.studio.api.assets.workspace.AssetWorkspaceAssetDetails;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

public interface AssetPaletteSession {
    void replaceDetails(AssetWorkspaceAssetDetails details);

    void replaceMaterialMetadata(AssetStudioGlyphMaterialMetadata metadata);

    boolean ready();

    AssetWorkspaceAssetDetails details();

    void beginEdit();

    void apply();

    void reset();

    void cancel();

    void moveToSelected(List<AssetWorkspaceBankCompositionFile> files);

    void moveToAvailable(List<AssetWorkspaceBankCompositionFile> files);

    void selectPreviewTile(AssetWorkspaceBankCompositionFile file);

    void selectPreviewPalette(AssetWorkspaceBankCompositionFile file);

    AssetPaletteState state();

    List<AssetStudioGlyphMaterialSchema> readySchemas();

    String nextPaletteId();

    boolean duplicatePaletteExists(String paletteId, String schemaId, List<String> colors);

    AssetStudioGlyphMaterialMetadata upsertPalette(
            String paletteId, String displayName, String schemaId, List<String> colors);

    AssetStudioGlyphMaterialMetadata removePalette(String paletteId);

    AssetWorkspaceBankCompositionFile paletteFileById(String paletteId);

    boolean paletteIsOriginal(AssetWorkspaceBankCompositionFile file);

    String generatedDisplayName(List<String> colors);
}
