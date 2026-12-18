package p.studio.core.assets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;

final class FileSystemAssetWorkspaceStorageTest {
    @TempDir Path tempDir;

    @Test
    void preparesAssetsRootAndDetectsOnlyContainedAssetManifests() throws Exception {
        final var storage = new FileSystemAssetWorkspaceStorage();
        final var project =
                new ProjectReference(
                        "main", "1", "pbs", 1, ProjectTarget.Game, tempDir.resolve("project"));

        assertTrue(storage.prepare(project).success());
        Files.createDirectories(storage.assetsRoot(project).resolve("scenes/main"));
        Files.writeString(storage.assetsRoot(project).resolve("scenes/main/asset.json"), "{}");

        assertTrue(storage.assetManifestExists(project, "scenes/main"));
        assertFalse(storage.assetManifestExists(project, "../outside"));
    }
}
