package p.studio.api.assets;

import java.util.Objects;

public record AssetSyncResult(AssetOperationStatus status, String summary) {
    public AssetSyncResult {
        Objects.requireNonNull(status, "status");
        summary = Objects.requireNonNullElse(summary, "").trim();
    }
}
