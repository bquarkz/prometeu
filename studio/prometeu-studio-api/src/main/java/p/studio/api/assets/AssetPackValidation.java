package p.studio.api.assets;

import java.util.List;

public record AssetPackValidation(
        AssetOperationStatus status,
        String summary,
        List<AssetPackValidationItem> assets) {
    public AssetPackValidation {
        assets = List.copyOf(assets);
    }

    public boolean canPack() {
        return assets.isEmpty();
    }
}
