package p.vfs.api;

import java.nio.file.Path;
import java.util.Map;

public record VfsSnapshot(
        long revision, Map<Path, VfsEntry> entries, boolean degraded, long healthRevision) {
    /** A negative health revision denotes an implementation without health history. */
    public VfsSnapshot(long revision, Map<Path, VfsEntry> entries, boolean degraded) {
        this(revision, entries, degraded, -1);
    }

    public VfsSnapshot {
        entries = Map.copyOf(entries);
    }
}
