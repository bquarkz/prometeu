package p.studio.core.assets.schema;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import p.studio.api.assets.schema.AssetColorSchemaRules;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

record AssetColorSchemaDraft(
        String schemaId,
        boolean existingSchema,
        boolean removeRequested,
        List<AssetWorkspaceBankCompositionFile> availableTiles,
        List<AssetWorkspaceBankCompositionFile> assignedTiles,
        List<String> preferredColors,
        boolean deriveColorsFromTiles) {

    AssetColorSchemaDraft {
        availableTiles = List.copyOf(availableTiles);
        assignedTiles = List.copyOf(assignedTiles);
        preferredColors = normalize(preferredColors);
    }

    static AssetColorSchemaDraft noSelection() {
        return new AssetColorSchemaDraft(
                null, false, false, List.of(), List.of(), List.of(), false);
    }

    AssetColorSchemaDraft moveToAssigned(
            List<AssetWorkspaceBankCompositionFile> files, AssetColorSchemaRules rules) {
        final List<AssetWorkspaceBankCompositionFile> nextAvailable =
                new ArrayList<>(availableTiles);
        final List<AssetWorkspaceBankCompositionFile> nextAssigned = new ArrayList<>(assignedTiles);
        for (AssetWorkspaceBankCompositionFile file : files) {
            if (nextAvailable.remove(file) && !nextAssigned.contains(file)) {
                nextAssigned.add(file);
            }
        }
        return withTiles(nextAvailable, nextAssigned, rules);
    }

    AssetColorSchemaDraft moveToAvailable(
            List<AssetWorkspaceBankCompositionFile> files, AssetColorSchemaRules rules) {
        final List<AssetWorkspaceBankCompositionFile> nextAvailable =
                new ArrayList<>(availableTiles);
        final List<AssetWorkspaceBankCompositionFile> nextAssigned = new ArrayList<>(assignedTiles);
        for (AssetWorkspaceBankCompositionFile file : files) {
            if (nextAssigned.remove(file) && !nextAvailable.contains(file)) {
                nextAvailable.add(file);
            }
        }
        return withTiles(nextAvailable, nextAssigned, rules);
    }

    AssetColorSchemaDraft moveAssignedUp(int index, AssetColorSchemaRules rules) {
        if (index <= 0 || index >= assignedTiles.size()) {
            return this;
        }
        final List<AssetWorkspaceBankCompositionFile> nextAssigned = new ArrayList<>(assignedTiles);
        final AssetWorkspaceBankCompositionFile file = nextAssigned.remove(index);
        nextAssigned.add(index - 1, file);
        return withTiles(availableTiles, nextAssigned, rules);
    }

    AssetColorSchemaDraft moveAssignedDown(int index, AssetColorSchemaRules rules) {
        if (index < 0 || index >= assignedTiles.size() - 1) {
            return this;
        }
        final List<AssetWorkspaceBankCompositionFile> nextAssigned = new ArrayList<>(assignedTiles);
        final AssetWorkspaceBankCompositionFile file = nextAssigned.remove(index);
        nextAssigned.add(index + 1, file);
        return withTiles(availableTiles, nextAssigned, rules);
    }

    AssetColorSchemaDraft markForRemoval() {
        if (schemaId == null || schemaId.isBlank()) {
            return this;
        }
        return new AssetColorSchemaDraft(
                schemaId,
                existingSchema,
                true,
                availableTiles,
                assignedTiles,
                preferredColors,
                deriveColorsFromTiles);
    }

    AssetColorSchemaDraft asUpdateDraft(AssetColorSchemaRules rules) {
        return new AssetColorSchemaDraft(
                schemaId,
                existingSchema,
                false,
                availableTiles,
                assignedTiles,
                orderedColors(rules),
                true);
    }

    List<String> orderedColors(AssetColorSchemaRules rules) {
        if (!deriveColorsFromTiles) {
            return preferredColors;
        }
        final LinkedHashSet<String> active = new LinkedHashSet<>();
        for (AssetWorkspaceBankCompositionFile tile : assignedTiles) {
            rules.tileColors(tile).stream()
                    .map(AssetColorSchemaDraft::normalize)
                    .forEach(active::add);
        }
        final List<String> ordered = new ArrayList<>();
        for (String preferredColor : preferredColors) {
            if (active.contains(preferredColor) && !ordered.contains(preferredColor)) {
                ordered.add(preferredColor);
            }
        }
        for (String color : active) {
            if (!ordered.contains(color)) {
                ordered.add(color);
            }
        }
        return List.copyOf(ordered);
    }

    private AssetColorSchemaDraft withTiles(
            List<AssetWorkspaceBankCompositionFile> nextAvailable,
            List<AssetWorkspaceBankCompositionFile> nextAssigned,
            AssetColorSchemaRules rules) {
        return new AssetColorSchemaDraft(
                schemaId,
                existingSchema,
                false,
                nextAvailable,
                nextAssigned,
                orderedColors(rules),
                true);
    }

    private static List<String> normalize(List<String> colors) {
        final List<String> normalized = new ArrayList<>();
        for (String color : colors) {
            if (color != null && !color.isBlank()) {
                normalized.add(normalize(color));
            }
        }
        return List.copyOf(normalized);
    }

    private static String normalize(String color) {
        return color.trim().toUpperCase();
    }
}
