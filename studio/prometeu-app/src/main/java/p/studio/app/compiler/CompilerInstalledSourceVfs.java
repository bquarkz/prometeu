package p.studio.app.compiler;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import p.studio.api.project.ProjectReference;
import p.vfs.api.VfsSnapshot;
import p.vfs.impl.CatalogVfs;
import p.vfs.impl.CatalogVfsSource;

/** Session adapter for observing installed sources by their opaque catalogue IDs. */
public final class CompilerInstalledSourceVfs implements AutoCloseable {
    private final CompilerProjectBundledSources catalogue;
    private final Map<String, Path> registered = new HashMap<>();
    private final Map<String, Integer> counts = new HashMap<>();
    private final CatalogVfs vfs = new CatalogVfs(this::load);
    private volatile Map<String, Path> active = Map.of();

    public CompilerInstalledSourceVfs(ProjectReference project) {
        catalogue = new CompilerProjectBundledSources(project);
    }

    /** Registers a consumer and returns its stable synthetic VFS path. */
    public synchronized Path register(String sourceId) {
        Objects.requireNonNull(sourceId);
        counts.merge(sourceId, 1, Integer::sum);
        var path =
                registered.computeIfAbsent(
                        sourceId, ignored -> Path.of(UUID.randomUUID().toString()));
        active = activePaths();
        return path;
    }

    /** Releases one consumer; the final release drops the tracked stream contents. */
    public void release(String sourceId) {
        Path released = null;
        synchronized (this) {
            Integer count = counts.get(sourceId);
            if (count == null) return;
            if (count > 1) counts.put(sourceId, count - 1);
            else {
                counts.remove(sourceId);
                released = registered.get(sourceId);
                active = activePaths();
            }
        }
        if (released != null) vfs.release(released);
    }

    private Map<String, Path> activePaths() {
        var paths = new HashMap<String, Path>();
        for (var id : counts.keySet()) paths.put(id, registered.get(id));
        return Map.copyOf(paths);
    }

    /** Returns VFS bytes for an actively registered source, or empty when unregistered. */
    public java.util.Optional<p.vfs.impl.CatalogVfsRead> read(String sourceId) throws IOException {
        var path = active.get(sourceId);
        if (path == null) return java.util.Optional.empty();
        if (!vfs.snapshot().entries().containsKey(path)) vfs.refresh();
        if (!vfs.snapshot().entries().containsKey(path)) return java.util.Optional.empty();
        return java.util.Optional.of(vfs.readWithEntry(path));
    }

    public boolean isCurrent(String sourceId, p.studio.api.project.SourceRevision revision) {
        Path path;
        synchronized (this) {
            path = registered.get(sourceId);
        }
        if (path == null) return false;
        var snapshot = vfs.snapshot();
        var entry = snapshot.entries().get(path);
        return !snapshot.degraded()
                && entry != null
                && entry.id().equals(revision.identity())
                && entry.revision() == revision.revision();
    }

    public boolean publishIfCurrent(
            String sourceId, p.studio.api.project.SourceRevision revision, Runnable publish) {
        Path path;
        synchronized (this) {
            path = registered.get(sourceId);
        }
        return path != null
                && vfs.publishIfCurrent(path, revision.identity(), revision.revision(), publish);
    }

    public CatalogVfs vfs() {
        return vfs;
    }

    /** Must be called off the UI thread, including after registering a source. */
    public VfsSnapshot refresh() throws IOException {
        return vfs.refresh();
    }

    private Map<Path, CatalogVfsSource> load() throws IOException {
        var result = new HashMap<Path, CatalogVfsSource>();
        var current = active;
        var members = catalogue.findSources(current.keySet(), () -> {});
        for (var entry : current.entrySet()) {
            var id = entry.getKey();
            var member = members.get(id);
            if (member == null || member.opener().isEmpty()) continue;
            var opener = member.opener().orElseThrow();
            result.put(
                    entry.getValue(),
                    new CatalogVfsSource() {
                        @Override
                        public String id() {
                            return id;
                        }

                        @Override
                        public InputStream open() throws IOException {
                            return opener.open();
                        }
                    });
        }
        return result;
    }

    @Override
    public void close() {
        synchronized (this) {
            counts.clear();
            registered.clear();
            active = Map.of();
        }
        vfs.close();
    }
}
