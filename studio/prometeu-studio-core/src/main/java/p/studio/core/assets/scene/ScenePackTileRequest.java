package p.studio.core.assets.scene;

public record ScenePackTileRequest(
        boolean active,
        int glyphId,
        int paletteId,
        boolean flipX,
        boolean flipY,
        String paletteRef,
        String artifactId) {

    public ScenePackTileRequest(
            boolean active,
            int glyphId,
            int paletteId,
            boolean flipX,
            boolean flipY,
            String paletteRef) {
        this(active, glyphId, paletteId, flipX, flipY, paletteRef, null);
    }

    public ScenePackTileRequest(
            boolean active, int glyphId, int paletteId, boolean flipX, boolean flipY) {
        this(active, glyphId, paletteId, flipX, flipY, null);
    }

    public ScenePackTileRequest {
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
}
