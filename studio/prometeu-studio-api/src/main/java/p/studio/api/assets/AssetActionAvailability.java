package p.studio.api.assets;

public record AssetActionAvailability(
        String action, boolean enabled, boolean visible, String reason) {}
