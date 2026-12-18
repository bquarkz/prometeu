package p.studio.core.assets.palette;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialArtifactBinding;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchema;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchemaStatus;
import p.studio.api.assets.schema.AssetColorSchemaRules;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

final class TestAssetColorSchemaRules implements AssetColorSchemaRules {
    @Override
    public AssetStudioGlyphMaterialSchemaStatus effectiveStatus(
            AssetStudioGlyphMaterialSchema schema,
            List<AssetWorkspaceBankCompositionFile> selectedTiles) {
        if (schema.status() == AssetStudioGlyphMaterialSchemaStatus.INCONSISTENT) {
            return AssetStudioGlyphMaterialSchemaStatus.INCONSISTENT;
        }
        final Map<String, AssetWorkspaceBankCompositionFile> selectedByArtifactId = new HashMap<>();
        for (AssetWorkspaceBankCompositionFile tile : selectedTiles) {
            if (artifactId(tile) != null) {
                selectedByArtifactId.put(artifactId(tile), tile);
            }
        }
        for (AssetStudioGlyphMaterialArtifactBinding binding : schema.artifactBindings()) {
            final AssetWorkspaceBankCompositionFile tile =
                    selectedByArtifactId.get(binding.artifactId());
            if (tile == null || !Objects.equals(binding.fingerprint(), fingerprint(tile))) {
                return AssetStudioGlyphMaterialSchemaStatus.INCONSISTENT;
            }
        }
        return AssetStudioGlyphMaterialSchemaStatus.OK;
    }

    @Override
    public boolean supportsSchemaAuthoring(AssetWorkspaceBankCompositionFile file) {
        return artifactId(file) != null && fingerprint(file) != null;
    }

    @Override
    public String artifactId(AssetWorkspaceBankCompositionFile file) {
        if (file == null
                || !(file.metadata().get("artifactId") instanceof String value)
                || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    @Override
    public String fingerprint(AssetWorkspaceBankCompositionFile file) {
        if (file == null) {
            return null;
        }
        return file.fingerprint() == null || file.fingerprint().isBlank()
                ? null
                : file.fingerprint().trim();
    }

    @Override
    public List<String> tileColors(AssetWorkspaceBankCompositionFile file) {
        return List.of();
    }
}
