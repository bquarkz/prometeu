package p.studio.api.assets.schema;

import java.util.List;
import java.util.Optional;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialMetadata;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchema;
import p.studio.api.assets.workspace.AssetWorkspaceAssetDetails;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

public interface AssetColorSchemaSession {
    void replaceDetails(AssetWorkspaceAssetDetails details);

    void replaceMaterialMetadata(AssetStudioGlyphMaterialMetadata metadata);

    boolean ready();

    void beginEdit();

    void apply();

    void reset();

    void cancel();

    void selectSchema(String schemaId);

    void createSchema();

    void markSelectedSchemaForRemoval();

    void moveToAssigned(List<AssetWorkspaceBankCompositionFile> files);

    void moveToAvailable(List<AssetWorkspaceBankCompositionFile> files);

    void moveAssignedUp(int index);

    void moveAssignedDown(int index);

    AssetColorSchemaState state();

    AssetStudioGlyphMaterialMetadata metadata();

    List<AssetStudioGlyphMaterialSchema> schemas();

    List<AssetWorkspaceBankCompositionFile> selectedTiles();

    List<AssetWorkspaceBankCompositionFile> availableTilesForCreate();

    List<AssetWorkspaceBankCompositionFile> availableTilesForEdit(String schemaId);

    boolean canRemove(String schemaId);

    Optional<AssetStudioGlyphMaterialSchema> findSchema(String schemaId);

    AssetStudioGlyphMaterialMetadata upsertSchema(
            String schemaId,
            List<AssetWorkspaceBankCompositionFile> assignedTiles,
            List<String> orderedColors);

    AssetStudioGlyphMaterialMetadata removeSchema(String schemaId);

    String nextSchemaId();

    int unassignedTileCount();
}
