package p.studio.core.project;

import java.nio.file.Path;

public final class RecoverySourceFaults {
    private RecoverySourceFaults() {}

    public static ProjectSourceFileReader beforeDirectoryForce(Path root, Runnable action) {
        return new ProjectSourceFileReader(
                root, (directory, dot) -> action.run(), SourceFileMetadata.nativeProbe());
    }
}
