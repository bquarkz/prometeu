package p.studio.core.assets;

import java.nio.file.*;
import java.util.concurrent.Callable;
import p.packer.PackerWorkspaceService;
import p.packer.messages.PackerProjectContext;

/**
 * Routes sidecar readers/writers through the same recoverable project boundary as packer readers.
 */
public final class ProjectAssetLane {
    private ProjectAssetLane() {}

    public static <T> T execute(PackerWorkspaceService packer, Path path, Callable<T> work) {
        Path root = projectRoot(path);
        if (packer != null && root != null)
            return packer.withProject(
                    new PackerProjectContext(root.getFileName().toString(), root), work);
        try {
            return work.call();
        } catch (RuntimeException domain) {
            throw domain;
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    public static Path projectRoot(Path path) {
        Path root = path.toAbsolutePath().normalize();
        while (root != null && !Files.isRegularFile(root.resolve("prometeu.json")))
            root = root.getParent();
        return root;
    }
}
