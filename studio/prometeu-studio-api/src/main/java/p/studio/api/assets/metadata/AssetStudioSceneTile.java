package p.studio.api.assets.metadata;

public record AssetStudioSceneTile(
        boolean active,
        int glyphId,
        int paletteId,
        boolean flipX,
        boolean flipY,
        String paletteRef,
        String artifactId) {

    public AssetStudioSceneTile(
            boolean active,
            int glyphId,
            int paletteId,
            boolean flipX,
            boolean flipY,
            String paletteRef) {
        this(active, glyphId, paletteId, flipX, flipY, paletteRef, null);
    }

    public AssetStudioSceneTile(
            boolean active, int glyphId, int paletteId, boolean flipX, boolean flipY) {
        this(active, glyphId, paletteId, flipX, flipY, null);
    }

    public AssetStudioSceneTile {
        if (artifactId != null && (artifactId.isBlank() || glyphId != 0))
            throw new IllegalArgumentException("Invalid explicit glyph reference");
        if (glyphId < 0) {
            throw new IllegalArgumentException("glyphId must be non-negative");
        }
        if (paletteRef != null && (paletteRef.isBlank() || paletteId != 0))
            throw new IllegalArgumentException("Invalid explicit palette reference");
        if (paletteId < 0) {
            throw new IllegalArgumentException("paletteId must be non-negative");
        }
    }

    public static AssetStudioSceneTile inactive(int paletteId) {
        return new AssetStudioSceneTile(false, 0, Math.max(0, paletteId), false, false);
    }
}
