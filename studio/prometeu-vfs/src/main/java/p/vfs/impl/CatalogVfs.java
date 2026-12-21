package p.vfs.impl;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import p.vfs.api.Vfs;
import p.vfs.api.VfsEntry;
import p.vfs.api.VfsEntryKind;
import p.vfs.api.VfsEvent;
import p.vfs.api.VfsEventKind;
import p.vfs.api.VfsObservation;
import p.vfs.api.VfsResult;
import p.vfs.api.VfsSnapshot;
import p.vfs.api.VfsStatus;

/** Read-only VFS over a reopenable catalogue. Refresh from a shared background worker. */
public final class CatalogVfs implements Vfs {
    private final Object operations = new Object();
    private final CatalogVfsLoader loader;
    private final Map<String, UUID> identities = new HashMap<>();
    private final Map<Path, byte[]> tracked = new HashMap<>();
    private final Map<Path, Long> releases = new HashMap<>();
    private final Set<Path> watched = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final CatalogVfsEvents events = new CatalogVfsEvents(this);
    private Map<Path, CatalogVfsSource> sources = Map.of();
    private volatile VfsSnapshot current = new VfsSnapshot(0, Map.of(), true, 0);
    private long revision;
    private volatile boolean closed;

    public CatalogVfs(CatalogVfsLoader loader) {
        this.loader = Objects.requireNonNull(loader);
    }

    @Override
    public VfsSnapshot snapshot() {
        checkOpen();
        return current;
    }

    @Override
    public synchronized VfsObservation observe(Consumer<VfsEvent> listener) {
        checkOpen();
        Objects.requireNonNull(listener);
        return new VfsObservation(current, events.register(listener));
    }

    @Override
    public byte[] read(Path path) throws IOException {
        return readWithEntry(path).bytes();
    }

    /** Reads content and its corresponding entry under the same operation lock. */
    public CatalogVfsRead readWithEntry(Path path) throws IOException {
        byte[] bytes;
        VfsEntry entry;
        synchronized (operations) {
            CatalogVfsSource source;
            long releaseGeneration;
            synchronized (this) {
                checkOpen();
                source = sources.get(path);
                releaseGeneration = releases.getOrDefault(path, 0L);
            }
            if (source == null) throw new IOException("Catalogue member not found");
            bytes = CatalogVfsLoading.readSource(source);
            synchronized (this) {
                checkOpen();
                byte[] fingerprint = CatalogVfsLoading.fingerprint(bytes);
                byte[] old = tracked.get(path);
                if (releaseGeneration == releases.getOrDefault(path, 0L)) {
                    tracked.put(path, fingerprint);
                    watched.add(path);
                }
                if (old == null
                        || !Arrays.equals(old, fingerprint)
                        || current.entries().get(path).size() != bytes.length) {
                    var entries = new HashMap<>(current.entries());
                    var prior = entries.get(path);
                    entries.put(
                            path,
                            new VfsEntry(
                                    prior.id(),
                                    path,
                                    prior.kind(),
                                    ++revision,
                                    bytes.length,
                                    0,
                                    prior.fileKey()));
                    current =
                            new VfsSnapshot(
                                    ++revision,
                                    entries,
                                    current.degraded(),
                                    current.healthRevision());
                    enqueue(VfsEventKind.CHANGED, "");
                }
                entry = current.entries().get(path);
            }
        }
        events.deliver();
        return new CatalogVfsRead(bytes, entry);
    }

    /** Runs a publication only while the captured entry is still current. */
    public boolean publishIfCurrent(
            Path path, java.util.UUID id, long expectedRevision, Runnable publish) {
        synchronized (this) {
            checkOpen();
            var entry = current.entries().get(path);
            if (current.degraded()
                    || entry == null
                    || !entry.id().equals(id)
                    || entry.revision() != expectedRevision) return false;
            publish.run();
            return true;
        }
    }

    /** Stops tracking content after the last consumer closes. */
    public synchronized void release(Path path) {
        releases.merge(path, 1L, Long::sum);
        watched.remove(path);
        tracked.remove(path);
    }

    @Override
    public synchronized void invalidate(Path path) {
        checkOpen();
    }

    @Override
    public VfsSnapshot refresh() throws IOException {
        VfsSnapshot result;
        IOException error = null;
        synchronized (operations) {
            synchronized (this) {
                checkOpen();
            }
            try {
                var loadedCatalog = CatalogVfsLoading.load(loader, watched);
                synchronized (this) {
                    checkOpen();
                    applyLoaded(loadedCatalog);
                    result = current;
                }
            } catch (IOException | RuntimeException failure) {
                synchronized (this) {
                    if (!closed && !current.degraded()) {
                        current = new VfsSnapshot(++revision, current.entries(), true, revision);
                        enqueue(VfsEventKind.DEGRADED, "Catalogue refresh failed");
                    }
                    result = current;
                }
                error =
                        failure instanceof IOException io
                                ? io
                                : new IOException("Catalogue refresh failed", failure);
            }
        }
        events.deliver();
        if (error != null) throw error;
        return result;
    }

    private void applyLoaded(CatalogVfsLoaded loadedCatalog) {
        var loaded = loadedCatalog.sources();
        var contents = loadedCatalog.contents();
        var lengths = loadedCatalog.lengths();
        var entries = new HashMap<Path, VfsEntry>();
        boolean changed = current.degraded() || !loaded.keySet().equals(sources.keySet());
        for (var item : loaded.entrySet()) {
            var path = item.getKey();
            var source = item.getValue();
            var prior = current.entries().get(path);
            var id = identities.computeIfAbsent(source.id(), ignored -> UUID.randomUUID());
            var bytes = contents.get(path);
            boolean modified =
                    prior == null
                            || !prior.id().equals(id)
                            || (bytes != null && !Arrays.equals(bytes, tracked.get(path)));
            long entryRevision = modified ? ++revision : prior.revision();
            if (modified) changed = true;
            entries.put(
                    path,
                    new VfsEntry(
                            id,
                            path,
                            VfsEntryKind.FILE,
                            entryRevision,
                            bytes == null ? 0 : lengths.get(path),
                            0,
                            source.id()));
        }
        sources = loaded;
        tracked.clear();
        contents.forEach((path, fingerprint) -> {
            if (watched.contains(path)) {
                tracked.put(path, fingerprint);
            }
        });
        if (changed) {
            boolean recovered = current.degraded();
            long healthRevision = recovered ? revision + 1 : current.healthRevision();
            current = new VfsSnapshot(++revision, entries, false, healthRevision);
            enqueue(recovered ? VfsEventKind.RECOVERED : VfsEventKind.CHANGED, "");
        }
    }

    private void enqueue(VfsEventKind kind, String detail) {
        events.enqueue(new VfsEvent(kind, current, detail));
    }

    private VfsResult unsupported() {
        checkOpen();
        return new VfsResult(VfsStatus.UNSUPPORTED, current, "Catalogue is read-only");
    }

    @Override
    public synchronized VfsResult write(Path path, long expectedRevision, byte[] bytes) {
        return unsupported();
    }

    @Override
    public synchronized VfsResult create(Path path, byte[] bytes) {
        return unsupported();
    }

    @Override
    public synchronized VfsResult createDirectory(Path path) {
        return unsupported();
    }

    @Override
    public synchronized VfsResult move(Path source, Path destination, long expectedRevision) {
        return unsupported();
    }

    @Override
    public synchronized VfsResult delete(Path path, long expectedRevision) {
        return unsupported();
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("VFS is closed");
    }

    @Override
    public synchronized void close() {
        closed = true;
        events.close();
    }
}
