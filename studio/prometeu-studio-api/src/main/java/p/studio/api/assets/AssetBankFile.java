package p.studio.api.assets;

import java.util.Map;

public record AssetBankFile(
        String path,
        String displayName,
        long size,
        long lastModified,
        String fingerprint,
        Map<String, Object> metadata) {
    public AssetBankFile {
        metadata = Map.copyOf(metadata);
    }
}
