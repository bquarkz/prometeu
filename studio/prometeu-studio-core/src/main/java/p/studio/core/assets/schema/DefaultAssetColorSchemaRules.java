package p.studio.core.assets.schema;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialArtifactBinding;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchema;
import p.studio.api.assets.metadata.AssetStudioGlyphMaterialSchemaStatus;
import p.studio.api.assets.schema.AssetColorSchemaRules;
import p.studio.api.assets.workspace.AssetWorkspaceBankCompositionFile;

public final class DefaultAssetColorSchemaRules implements AssetColorSchemaRules {
    @Override
    public AssetStudioGlyphMaterialSchemaStatus effectiveStatus(
            AssetStudioGlyphMaterialSchema schema,
            List<AssetWorkspaceBankCompositionFile> selectedTiles) {
        if (schema.status() == AssetStudioGlyphMaterialSchemaStatus.INCONSISTENT) {
            return AssetStudioGlyphMaterialSchemaStatus.INCONSISTENT;
        }
        final Map<String, AssetWorkspaceBankCompositionFile> selectedByArtifactId = new HashMap<>();
        for (AssetWorkspaceBankCompositionFile tile : selectedTiles) {
            final String artifactId = artifactId(tile);
            if (artifactId != null) {
                selectedByArtifactId.put(artifactId, tile);
            }
        }
        for (AssetStudioGlyphMaterialArtifactBinding binding : schema.artifactBindings()) {
            final AssetWorkspaceBankCompositionFile selectedTile =
                    selectedByArtifactId.get(binding.artifactId());
            if (selectedTile == null
                    || !Objects.equals(binding.fingerprint(), fingerprint(selectedTile))) {
                return AssetStudioGlyphMaterialSchemaStatus.INCONSISTENT;
            }
        }
        return AssetStudioGlyphMaterialSchemaStatus.OK;
    }

    @Override
    public boolean supportsSchemaAuthoring(AssetWorkspaceBankCompositionFile file) {
        return file != null && artifactId(file) != null && fingerprint(file) != null;
    }

    @Override
    public String artifactId(AssetWorkspaceBankCompositionFile file) {
        if (file == null) {
            return null;
        }
        final Object artifactId = file.metadata().get("artifactId");
        if (artifactId instanceof String value && !value.isBlank()) {
            return value.trim();
        }
        return null;
    }

    @Override
    public String fingerprint(AssetWorkspaceBankCompositionFile file) {
        if (file == null) {
            return null;
        }
        if (file.fingerprint() != null && !file.fingerprint().isBlank()) {
            return file.fingerprint().trim();
        }
        final Object selectedFingerprint = file.metadata().get("selectedFingerprint");
        if (selectedFingerprint instanceof String value && !value.isBlank()) {
            return value.trim();
        }
        return null;
    }

    @Override
    public List<String> tileColors(AssetWorkspaceBankCompositionFile file) {
        final Map<String, Object> palette = nestedMap(file.metadata(), "palette");
        if (palette == null) {
            return List.of();
        }
        final List<String> colors = new ArrayList<>();
        final Object rgbaColors = palette.get("rgba8888");
        if (rgbaColors instanceof Iterable<?> rgbaIterable) {
            for (Object item : rgbaIterable) {
                if (!(item instanceof Number number)) {
                    continue;
                }
                final int value = number.intValue();
                final int alpha = value & 0xFF;
                colors.add(
                        alpha == 0xFF
                                ? String.format(
                                        "#%02X%02X%02X",
                                        (value >>> 24) & 0xFF,
                                        (value >>> 16) & 0xFF,
                                        (value >>> 8) & 0xFF)
                                : String.format(
                                        "#%02X%02X%02X%02X",
                                        (value >>> 24) & 0xFF,
                                        (value >>> 16) & 0xFF,
                                        (value >>> 8) & 0xFF,
                                        alpha));
            }
            if (!colors.isEmpty()) {
                return List.copyOf(colors);
            }
        }
        final Object originalColors = palette.get("originalArgb8888");
        if (originalColors instanceof Iterable<?> argbIterable) {
            for (Object item : argbIterable) {
                if (item instanceof Number number) {
                    colors.add(
                            String.format(
                                    "#%02X%02X%02X",
                                    (number.intValue() >> 16) & 0xFF,
                                    (number.intValue() >> 8) & 0xFF,
                                    number.intValue() & 0xFF));
                }
            }
        }
        return List.copyOf(colors);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> nestedMap(Map<String, Object> metadata, String key) {
        final Object value = metadata.get(key);
        return value instanceof Map<?, ?> nested ? (Map<String, Object>) nested : null;
    }
}
