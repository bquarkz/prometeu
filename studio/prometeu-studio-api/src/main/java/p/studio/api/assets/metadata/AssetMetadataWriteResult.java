package p.studio.api.assets.metadata;

import java.util.Objects;

public record AssetMetadataWriteResult(boolean successful, String message) {
    public AssetMetadataWriteResult {
        message = Objects.requireNonNullElse(message, "");
    }

    public static AssetMetadataWriteResult success() {
        return new AssetMetadataWriteResult(true, "");
    }

    public static AssetMetadataWriteResult failure(String message) {
        return new AssetMetadataWriteResult(false, message);
    }
}
