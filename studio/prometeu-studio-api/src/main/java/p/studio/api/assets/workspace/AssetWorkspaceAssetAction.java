package p.studio.api.assets.workspace;

import java.util.Objects;

public record AssetWorkspaceAssetAction(
        String action,
        boolean enabled,
        boolean visible,
        String reason) {

    public AssetWorkspaceAssetAction {
        action = Objects.requireNonNull(action, "action").trim();
        reason = reason == null ? null : reason.trim();
        if (reason != null && reason.isBlank()) {
            reason = null;
        }
    }
}
