package p.studio.api.assets.schema;

import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchema;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchemaStatus;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

import java.util.List;

public interface AssetColorSchemaRules {
    AssetStudioGlyphMaterialSchemaStatus effectiveStatus(
            AssetStudioGlyphMaterialSchema schema,
            List<AssetWorkspaceBankCompositionFile> selectedTiles);

    boolean supportsSchemaAuthoring(AssetWorkspaceBankCompositionFile file);

    String artifactId(AssetWorkspaceBankCompositionFile file);

    String fingerprint(AssetWorkspaceBankCompositionFile file);

    List<String> tileColors(AssetWorkspaceBankCompositionFile file);
}
