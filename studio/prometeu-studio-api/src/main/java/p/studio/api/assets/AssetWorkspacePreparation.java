package p.studio.api.assets;

import java.nio.file.Path;
import java.util.Objects;

public record AssetWorkspacePreparation(boolean success, Path assetsRoot, String message) {
    public AssetWorkspacePreparation {
        assetsRoot = Objects.requireNonNull(assetsRoot, "assetsRoot").toAbsolutePath().normalize();
        message = Objects.requireNonNullElse(message, "");
    }
}
