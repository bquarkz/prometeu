package p.studio.core.assets;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import p.studio.api.assets.AssetWorkspacePreparation;
import p.studio.api.assets.AssetWorkspaceStorage;
import p.studio.api.project.ProjectReference;

public final class FileSystemAssetWorkspaceStorage implements AssetWorkspaceStorage {
    private p.studio.api.automation.ProjectAccess access =
            new p.studio.core.project.ProjectAccessRegistry();

    public FileSystemAssetWorkspaceStorage() {}

    public FileSystemAssetWorkspaceStorage(p.studio.api.automation.ProjectAccess access) {
        this();
        this.access = java.util.Objects.requireNonNull(access);
    }

    @Override
    public Path assetsRoot(ProjectReference projectReference) {
        return Objects.requireNonNull(projectReference, "projectReference")
                .rootPath()
                .resolve("assets")
                .toAbsolutePath()
                .normalize();
    }

    @Override
    public AssetWorkspacePreparation prepare(ProjectReference projectReference) {
        try (p.studio.api.automation.ManualLease accessLease =
                access.enterManual(projectReference.rootPath())) {
            final Path root = assetsRoot(projectReference);
            try {
                Files.createDirectories(root);
                return new AssetWorkspacePreparation(true, root, "");
            } catch (IOException exception) {
                return new AssetWorkspacePreparation(
                        false,
                        root,
                        Objects.requireNonNullElse(
                                exception.getMessage(), "Unable to prepare assets directory."));
            }
        }
    }

    @Override
    public boolean assetManifestExists(
            ProjectReference projectReference, String relativeAssetRoot) {
        final String candidate = Objects.requireNonNullElse(relativeAssetRoot, "").trim();
        if (candidate.isBlank()) {
            return false;
        }
        final Path root = assetsRoot(projectReference);
        final Path assetRoot = root.resolve(candidate).toAbsolutePath().normalize();
        return assetRoot.startsWith(root) && Files.isRegularFile(assetRoot.resolve("asset.json"));
    }
}
