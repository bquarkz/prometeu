package p.studio.core.session;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Optional;
import java.util.Set;
import p.vfs.api.VfsEntry;
import p.vfs.api.VfsEntryKind;
import p.vfs.api.VfsSnapshot;

/** Projects the project VFS onto the inputs visible to language analysis. */
final class HighlightProjectSourceVersions {
    private static final Path STUDIO_STATE = Path.of(".studio");
    private long rawRevision = -1;
    private VfsSnapshot projected;
    private Set<Path> excludedIndices = Set.of();

    /** Compares both revisions under the same policy when exclusions change between events. */
    synchronized Optional<VfsSnapshot> change(
            VfsSnapshot before, VfsSnapshot after, Set<Path> indices) {
        var old = before == null ? null : project(before, indices);
        var next = project(after, indices);
        return next.equals(old) ? Optional.empty() : Optional.of(next);
    }

    synchronized VfsSnapshot project(VfsSnapshot raw, Set<Path> indices) {
        if (projected != null
                && (raw.revision() < rawRevision
                        || raw.revision() == rawRevision && excludedIndices.equals(indices)))
            return projected;
        var entries = new HashMap<>(raw.entries());
        entries.keySet().removeIf(path -> path.startsWith(STUDIO_STATE) || indices.contains(path));
        for (var index : indices) {
            var parent = index.getParent();
            if (parent == null) continue;
            entries.computeIfPresent(
                    parent,
                    (path, entry) ->
                            entry.kind() == VfsEntryKind.DIRECTORY
                                    ? new VfsEntry(
                                            entry.id(),
                                            path,
                                            entry.kind(),
                                            0,
                                            0,
                                            0,
                                            entry.fileKey())
                                    : entry);
        }
        // File entries represent source changes. The directory's identity remains relevant,
        // but atomic replacement of an index updates its directory's timestamp as well.
        excludedIndices = indices;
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
