package p.vfs.api;

import java.nio.file.Path;
import java.util.Map;

public record VfsSnapshot(long revision, Map<Path, VfsEntry> entries, boolean degraded) {
    public VfsSnapshot {
        entries = Map.copyOf(entries);
    }
}
