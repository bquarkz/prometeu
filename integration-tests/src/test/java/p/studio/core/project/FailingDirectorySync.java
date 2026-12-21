package p.studio.core.project;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

public final class FailingDirectorySync {
    private FailingDirectorySync() {}

    public static ProjectSourceFileReader reader(Path root, AtomicBoolean fail) {
        return new ProjectSourceFileReader(
                root,
                (directory, dot) -> {
                    if (fail.compareAndSet(true, false))
                        throw new IOException("Injected directory sync failure");
                },
                SourceFileMetadata.nativeProbe());
    }
}
