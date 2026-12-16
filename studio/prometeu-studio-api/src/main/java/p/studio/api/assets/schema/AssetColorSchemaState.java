package p.studio.api.assets.schema;

import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

import java.util.List;
import java.util.Objects;

public record AssetColorSchemaState(
        boolean editing,
        boolean dirty,
        String schemaId,
        boolean existingSchema,
        boolean removeRequested,
        List<AssetWorkspaceBankCompositionFile> availableTiles,
        List<AssetWorkspaceBankCompositionFile> assignedTiles,
        List<String> orderedColors) {

    public AssetColorSchemaState {
        availableTiles = List.copyOf(Objects.requireNonNull(availableTiles, "availableTiles"));
        assignedTiles = List.copyOf(Objects.requireNonNull(assignedTiles, "assignedTiles"));
        orderedColors = List.copyOf(Objects.requireNonNull(orderedColors, "orderedColors"));
    }

    public boolean selected() {
        return schemaId != null && !schemaId.isBlank();
    }
}
