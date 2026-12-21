package p.studio.core.session;

import java.nio.file.Path;
import java.util.HashMap;
import p.vfs.api.VfsSnapshot;

/** Projects the project VFS onto the inputs visible to language analysis. */
final class HighlightProjectSourceVersions {
    private static final Path STUDIO_STATE = Path.of(".studio");
    private long rawRevision = -1;
    private VfsSnapshot projected;

    synchronized VfsSnapshot project(VfsSnapshot raw) {
        if (projected != null && raw.revision() <= rawRevision) return projected;
        var entries = new HashMap<>(raw.entries());
        entries.keySet().removeIf(path -> path.startsWith(STUDIO_STATE));
        if (projected == null
                || projected.degraded() != raw.degraded()
                || raw.healthRevision() < 0
                || projected.healthRevision() != raw.healthRevision()
                || !projected.entries().equals(entries)) {
            projected =
                    new VfsSnapshot(raw.revision(), entries, raw.degraded(), raw.healthRevision());
        }
        rawRevision = raw.revision();
        return projected;
    }
}
