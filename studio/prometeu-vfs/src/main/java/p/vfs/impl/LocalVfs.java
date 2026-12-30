package p.vfs.impl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import p.vfs.api.*;

/** Local implementation. It does not claim atomic compare-and-swap against external processes. */
public final class LocalVfs implements Vfs {
    private final LocalVfsOptions options;
    final Map<Path, ScannedEntry> scanned = new HashMap<>();
    private final LinkedHashMap<Path, byte[]> cache = new LinkedHashMap<>(16, .75f, true);

    private final Set<ListenerRegistration> listeners =
            Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<Path> staging = new HashSet<>();
    final Map<Path, IdentityOverride> identityOverrides = new HashMap<>();
    private final LocalVfsMutations mutations = new LocalVfsMutations(this);
    final LocalVfsPaths paths;
    private final LocalVfsScanner scanner;
    private final ExecutorService delivery =
            Executors.newSingleThreadExecutor(r -> {
                var thread = new Thread(r, "vfs-events");
                thread.setDaemon(true);
                return thread;
            });
    private final LocalVfsWatcher watcher;
    private long cachedBytes;
    private long nextRevision;
    volatile VfsSnapshot current = new VfsSnapshot(0, Map.of(), true, 0);
    private volatile boolean closed;
    private volatile boolean closing;
    private volatile boolean watcherHealthy;

    public static LocalVfs open(Path root) throws IOException {
        return open(root, LocalVfsOptions.defaults());
    }

    public static LocalVfs open(Path root, LocalVfsOptions options) throws IOException {
        return new LocalVfs(root, options, () -> root.getFileSystem().newWatchService());
    }

    static LocalVfs open(Path root, LocalVfsOptions options, WatchFactory factory)
            throws IOException {
        return new LocalVfs(root, options, factory);
    }

    private LocalVfs(Path root, LocalVfsOptions options, WatchFactory factory) throws IOException {
        Objects.requireNonNull(factory);
        var normalizedRoot = root.toAbsolutePath().normalize();
        this.options = Objects.requireNonNull(options);
        paths = new LocalVfsPaths(normalizedRoot, options);
        scanner =
                new LocalVfsScanner(
                        normalizedRoot, options, paths, scanned, staging, () -> closing);
        refresh();
        watcher = new LocalVfsWatcher(this, normalizedRoot, options, factory);
        watcher.start();
    }

    @Override
    public VfsSnapshot snapshot() {
        ensureOpen();
        return current;
    }

    @Override
    public synchronized VfsObservation observe(Consumer<VfsEvent> listener) {
        ensureOpen();
        Objects.requireNonNull(listener);
        ListenerRegistration registration = new ListenerRegistration(listener);
        listeners.add(registration);
        return new VfsObservation(
                current,
                () -> {
                    synchronized (LocalVfs.this) {
                        registration.active = false;
                        listeners.remove(registration);
                    }
                });
    }

    @Override
    public synchronized void invalidate(Path path) {
        ensureOpen();
        Path relative = paths.relative(path);
        removeCache(relative);
    }

    @Override
    public synchronized byte[] read(Path path) throws IOException {
        ensureOpen();
        Path relative = paths.relative(path);
        Path absolute = paths.checked(relative, true);
        if (!Files.isRegularFile(absolute, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Not a regular file: " + relative);
        byte[] value = cache.get(relative);
        if (value == null) {
            try (InputStream input = Files.newInputStream(absolute, LinkOption.NOFOLLOW_LINKS)) {
                value = input.readAllBytes();
            }
            if (!contentMatches(relative, value)) {
                refresh();
                if (!contentMatches(relative, value))
                    throw new IOException("File changed while reading: " + relative);
            }
            if (value.length <= options.cacheBytes()) {
                while (!cache.isEmpty() && cachedBytes + value.length > options.cacheBytes())
                    removeCache(cache.keySet().iterator().next());
                cache.put(relative, value);
                cachedBytes += value.length;
            }
        }
        return value.clone();
    }

    @Override
    public synchronized VfsSnapshot refresh() throws IOException {
        return reconcile(true, Set.of());
    }

    synchronized VfsSnapshot reconcile(boolean full, Set<Path> dirty) throws IOException {
        ensureOpen();
        try {
            Map<Path, ScannedEntry> observed = null;
            for (int attempt = 0; attempt < 4; attempt++) {
                try {
                    observed = scanner.scan(full, dirty);
                    break;
                } catch (LocalVfsScanner.ChangedDuringScan changed) {
                    if (attempt == 3) throw changed;
                }
            }
            Map<Path, VfsEntry> entries = new HashMap<>();
            boolean changed = observed.size() != scanned.size();
            for (var item : observed.entrySet()) {
                Path path = item.getKey();
                ScannedEntry fresh = item.getValue();
                ScannedEntry old = scanned.get(path);
                VfsEntry previous = current.entries().get(path);
                boolean same = LocalVfsScanner.same(old, fresh);
                if (!same) changed = true;
                boolean sameIdentity =
                        previous != null
                                && previous.kind() == fresh.kind()
                                && ((fresh.key() != null
                                                && Objects.equals(previous.fileKey(), fresh.key()))
                                        || (fresh.key() == null && same));
                IdentityOverride override = identityOverrides.get(path);
                boolean evidenced =
                        override != null
                                && override.key() != null
                                && override.kind() == fresh.kind()
                                && override.key().equals(fresh.key());
                UUID id = UUID.randomUUID();
                if (evidenced) {
                    id = override.id();
                } else if (sameIdentity) {
                    id = previous.id();
                }
                long revision = same && previous != null ? previous.revision() : ++nextRevision;
                entries.put(
                        path,
                        new VfsEntry(
                                id,
                                path,
                                fresh.kind(),
                                revision,
                                fresh.size(),
                                fresh.modified(),
                                fresh.key()));
            }
            for (Path cached : new ArrayList<>(cache.keySet())) {
                if (!LocalVfsScanner.same(scanned.get(cached), observed.get(cached)))
                    removeCache(cached);
            }
            boolean recovered = current.degraded() && watcherHealthy;
            if (changed || recovered) {
                long healthRevision = recovered ? nextRevision + 1 : current.healthRevision();
                current = new VfsSnapshot(++nextRevision, entries, !watcherHealthy, healthRevision);
                scanned.clear();
                scanned.putAll(observed);
                publish(
                        recovered ? VfsEventKind.RECOVERED : VfsEventKind.CHANGED,
                        recovered
                                ? "Reconciled after degraded observation"
                                : "Reconciled filesystem changes");
            }
            return current;
        } catch (IOException failure) {
            degrade("Refresh failed: " + failure.getMessage());
            throw failure;
        }
    }

    /** Validates a revision, delegates publication, and verifies the resulting bytes. */
    public synchronized VfsResult writeGuarded(
            Path path, long expectedRevision, byte[] bytes, VfsGuardedWrite publisher)
            throws IOException {
        return mutations.writeGuarded(path, expectedRevision, bytes, publisher);
    }

    @Override
    public synchronized VfsResult write(Path path, long expectedRevision, byte[] bytes)
            throws IOException {
        return mutations.write(path, expectedRevision, bytes);
    }

    /** Publishes through a secure writer after checking that the destination is vacant. */
    public synchronized VfsResult createGuarded(Path path, byte[] bytes, VfsGuardedWrite publisher)
            throws IOException {
        return mutations.createGuarded(path, bytes, publisher);
    }

    @Override
    public synchronized VfsResult create(Path path, byte[] bytes) throws IOException {
        return mutations.create(path, bytes);
    }

    @Override
    public synchronized VfsResult createDirectory(Path path) throws IOException {
        return mutations.createDirectory(path);
    }

    /** Moves an exact revision using a caller-provided identity-checked publisher. */
    public synchronized VfsResult moveGuarded(
            Path source, Path destination, long expectedRevision, VfsGuardedMove publisher)
            throws IOException {
        return mutations.moveGuarded(source, destination, expectedRevision, publisher);
    }

    @Override
    public synchronized VfsResult move(Path source, Path destination, long expectedRevision)
            throws IOException {
        return mutations.move(source, destination, expectedRevision);
    }

    @Override
    public synchronized VfsResult delete(Path path, long expectedRevision) throws IOException {
        return mutations.delete(path, expectedRevision);
    }

    VfsResult validate(Path path, long revision, VfsEntryKind kind) {
        VfsEntry entry = current.entries().get(path);
        if (entry == null) return result(VfsStatus.NOT_FOUND, "Entry does not exist");
        if (entry.revision() != revision) return result(VfsStatus.CONFLICT, "Revision changed");
        if (kind != null && entry.kind() != kind)
            return result(VfsStatus.UNSUPPORTED, "Unsupported entry kind");
        return null;
    }

    VfsResult confirmed(java.util.function.BooleanSupplier check) {
        try {
            refresh();
            if (!check.getAsBoolean())
                return uncertain(new IOException("Postcondition could not be verified"));
            return result(VfsStatus.APPLIED, "");
        } catch (IOException error) {
            return uncertain(error);
        } catch (IllegalStateException error) {
            if (closing)
                return uncertain(
                        new IOException("VFS closed before mutation could be verified", error));
            throw error;
        }
    }

    boolean contentMatches(Path path, byte[] bytes) {
        ScannedEntry value = scanned.get(path);
        if (value == null || value.kind() != VfsEntryKind.FILE) return false;
        try {
            return Arrays.equals(
                    value.digest(), MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    VfsResult uncertain(IOException error) {
        clearCache();
        degrade("Mutation outcome uncertain: " + error.getMessage());
        return result(VfsStatus.UNCERTAIN, error.toString());
    }

    VfsResult result(VfsStatus status, String message) {
        return new VfsResult(status, current, message);
    }

    private void removeCache(Path path) {
        byte[] removed = cache.remove(path);
        if (removed != null) cachedBytes -= removed.length;
    }

    private void clearCache() {
        cache.clear();
        cachedBytes = 0;
    }

    void ensureOpen() {
        if (closed || closing) throw new IllegalStateException("VFS is closed");
    }

    synchronized void markObservationLoss(String detail) {
        watcherHealthy = false;
        degrade(detail);
    }

    synchronized void markWatcherReady() {
        watcherHealthy = true;
    }

    synchronized void degrade(String detail) {
        if (closed) return;
        clearCache();
        current = new VfsSnapshot(++nextRevision, current.entries(), true, nextRevision);
        publish(VfsEventKind.DEGRADED, detail);
    }

    private void publish(VfsEventKind kind, String detail) {
        VfsEvent event = new VfsEvent(kind, current, detail);
        var targets = List.copyOf(listeners);
        if (!targets.isEmpty())
            delivery.execute(() -> {
                for (var listener : targets) {
                    synchronized (LocalVfs.this) {
                        if (closed || !listener.active) continue;
                    }
                    try {
                        listener.callback.accept(event);
                    } catch (Throwable ignored) {
                        /* isolate subscribers */
                    }
                }
            });
    }

    boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        closing = true;
        synchronized (this) {
            if (closed) return;
            closed = true;
            listeners.clear();
            clearCache();
            watcher.closeService();
        }
        watcher.stop();
        delivery.shutdownNow();
    }
}
