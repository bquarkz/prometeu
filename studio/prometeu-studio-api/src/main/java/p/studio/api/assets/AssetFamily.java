package p.studio.api.assets;

public enum AssetFamily {
    GLYPH_BANK("glyph_bank"),
    // Editorial name retained by Studio; its current tilemap projection publishes a native
    // TilemapBank.
    SCENE_BANK("scene_bank"),
    SOUND_BANK("sound_bank"),
    ROM("rom"),
    UNKNOWN("unknown");

    private final String manifestType;

    AssetFamily(String manifestType) {
        this.manifestType = manifestType;
    }

    public String manifestType() {
        return manifestType;
    }

    public boolean matchesQuery(String normalizedQuery) {
        return manifestType.contains(normalizedQuery);
    }
}
