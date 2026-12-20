package p.vfs.impl;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import p.vfs.api.*;

/** Local implementation. It does not claim atomic compare-and-swap against external processes. */
public final class LocalVfs implements Vfs {
    private final Path root;
    private final WatchFactory watchFactory;
    private final LocalVfsOptions options;
    private final Map<Path, ScannedEntry> scanned = new HashMap<>();
    private final LinkedHashMap<Path, byte[]> cache = new LinkedHashMap<>(16, .75f, true);

    private final Set<ListenerRegistration> listeners =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Path> staging = new HashSet<>();
    private final Map<Path, IdentityOverride> identityOverrides = new HashMap<>();
    private final Object rootKey;
    private final ExecutorService delivery =
            Executors.newSingleThreadExecutor(r -> {
                var thread = new Thread(r, "vfs-events");
                thread.setDaemon(true);
                return thread;
            });
    private final Thread watcher;
    private long cachedBytes;
    private long nextRevision;
    private VfsSnapshot current = new VfsSnapshot(0, Map.of(), true);
    private volatile boolean closed;
    private volatile boolean closing;
    private volatile boolean watcherHealthy;
    private volatile WatchService watchService;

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
        this.watchFactory = Objects.requireNonNull(factory);
        this.root = root.toAbsolutePath().normalize();
        this.options = Objects.requireNonNull(options);
        if (Files.isSymbolicLink(this.root)
                || !Files.isDirectory(this.root, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Root must be a non-symlink directory");
        rootKey =
                Files.readAttributes(
                                this.root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                        .fileKey();
        refresh();
        watcher = new Thread(this::watchLoop, "vfs-watcher");
        watcher.setDaemon(true);
        watcher.start();
    }

    @Override
    public synchronized VfsSnapshot snapshot() {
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
        Path relative = relative(path);
        removeCache(relative);
    }

    @Override
    public synchronized byte[] read(Path path) throws IOException {
        ensureOpen();
        Path relative = relative(path);
        Path absolute = checked(relative, true);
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

    private synchronized VfsSnapshot reconcile(boolean full, Set<Path> dirty) throws IOException {
        ensureOpen();
        try {
            Map<Path, ScannedEntry> observed = scan(full, dirty);
            Map<Path, VfsEntry> entries = new HashMap<>();
            boolean changed = observed.size() != scanned.size();
            for (var item : observed.entrySet()) {
                Path path = item.getKey();
                ScannedEntry fresh = item.getValue();
                ScannedEntry old = scanned.get(path);
                VfsEntry previous = current.entries().get(path);
                boolean same = same(old, fresh);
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
                if (!same(scanned.get(cached), observed.get(cached))) removeCache(cached);
            }
            boolean recovered = current.degraded() && watcherHealthy;
            if (changed || recovered) {
                current = new VfsSnapshot(++nextRevision, entries, !watcherHealthy);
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

    private static boolean same(ScannedEntry a, ScannedEntry b) {
        return a != null
                && b != null
                && a.kind() == b.kind()
                && a.size() == b.size()
                && a.modified() == b.modified()
                && Objects.equals(a.key(), b.key())
                && Arrays.equals(a.digest(), b.digest());
    }

    private static VfsEntryKind kindOf(BasicFileAttributes attributes) {
        if (attributes.isSymbolicLink()) return VfsEntryKind.SYMLINK;
        if (attributes.isDirectory()) return VfsEntryKind.DIRECTORY;
        if (attributes.isRegularFile()) return VfsEntryKind.FILE;
        return VfsEntryKind.OTHER;
    }

    private Map<Path, ScannedEntry> scan(boolean full, Set<Path> dirty) throws IOException {
        validateRoot();
        Map<Path, ScannedEntry> result = new HashMap<>();
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    private void add(Path file, BasicFileAttributes attrs) throws IOException {
                        if (file.equals(root) || staging.contains(file)) return;
                        VfsEntryKind kind = kindOf(attrs);
                        Path relative = root.relativize(file);
                        ScannedEntry old = scanned.get(relative);
                        String key = Objects.toString(attrs.fileKey(), null);
                        boolean unchanged =
                                old != null
                                        && old.kind() == kind
                                        && old.size() == attrs.size()
                                        && old.modified() == attrs.lastModifiedTime().toMillis()
                                        && Objects.equals(old.key(), key);
                        boolean touched = dirty.stream().anyMatch(relative::startsWith);
                        byte[] digest = null;
                        if (kind == VfsEntryKind.FILE) {
                            digest = !full && unchanged && !touched ? old.digest() : digest(file);
                        }
                        BasicFileAttributes after =
                                Files.readAttributes(
                                        file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (!attrs.equals(after)
                                && (attrs.size() != after.size()
                                        || !attrs.lastModifiedTime()
                                                .equals(after.lastModifiedTime())
                                        || !Objects.equals(attrs.fileKey(), after.fileKey())))
                            throw new IOException("File changed while scanning: " + file);
                        result.put(
                                relative,
                                new ScannedEntry(
                                        kind,
                                        attrs.size(),
                                        attrs.lastModifiedTime().toMillis(),
                                        key,
                                        digest));
                    }

                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                            throws IOException {
                        add(dir, attrs);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                            throws IOException {
                        add(file, attrs);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException error)
                            throws IOException {
                        throw error;
                    }
                });
        return result;
    }

    private byte[] digest(Path file) throws IOException {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    if (closing) throw new IOException("VFS is closing");
                    hash.update(buffer, 0, n);
                }
            }
            return hash.digest();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @Override
    public synchronized VfsResult write(Path path, long expectedRevision, byte[] bytes)
            throws IOException {
        ensureOpen();
        Objects.requireNonNull(bytes);
        Path relative = relative(path);
        refresh();
        VfsResult invalid = validate(relative, expectedRevision, VfsEntryKind.FILE);
        if (invalid != null) return invalid;
        Path target = checked(relative, true);
        Path temporary = Files.createTempFile(target.getParent(), ".vfs-", ".tmp");
        staging.add(temporary);
        boolean attempted = false;
        try {
            Object initialStagingKey =
                    Files.readAttributes(
                                    temporary, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                            .fileKey();
            try (var stream =
                    Files.newOutputStream(
                            temporary,
                            StandardOpenOption.WRITE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            LinkOption.NOFOLLOW_LINKS)) {
                stream.write(bytes);
            }
            Object currentStagingKey =
                    Files.readAttributes(
                                    temporary, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                            .fileKey();
            if (initialStagingKey != null && !initialStagingKey.equals(currentStagingKey))
                throw new IOException("Staging file was replaced");
            if (!copyAccessAttributes(target, temporary))
                return result(VfsStatus.UNSUPPORTED, "Cannot preserve access attributes");
            refresh();
            invalid = validate(relative, expectedRevision, VfsEntryKind.FILE);
            if (invalid != null) return invalid;
            checked(relative, true);
            String stagedKey =
                    Objects.toString(
                            Files.readAttributes(
                                            temporary,
                                            BasicFileAttributes.class,
                                            LinkOption.NOFOLLOW_LINKS)
                                    .fileKey(),
                            null);
            attempted = true;
            Files.move(
                    temporary,
                    target,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            identityOverrides.put(
                    relative,
                    new IdentityOverride(
                            current.entries().get(relative).id(), VfsEntryKind.FILE, stagedKey));
            try {
                return confirmed(() -> contentMatches(relative, bytes));
            } finally {
                identityOverrides.clear();
            }
        } catch (AtomicMoveNotSupportedException unsupported) {
            return new VfsResult(
                    VfsStatus.UNSUPPORTED, current, "Atomic replacement is not supported");
        } catch (IOException failure) {
            if (attempted) return uncertain(failure);
            throw failure;
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException error) {
                degrade("Temporary file cleanup failed: " + error.getMessage());
            } finally {
                staging.remove(temporary);
            }
        }
    }

    @Override
    public synchronized VfsResult create(Path path, byte[] bytes) throws IOException {
        ensureOpen();
        Objects.requireNonNull(bytes);
        Path relative = relative(path);
        refresh();
        if (current.entries().containsKey(relative))
            return result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        Path target = checked(relative, false);
        boolean attempted = false;
        try {
            attempted = true;
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return confirmed(() -> contentMatches(relative, bytes));
        } catch (FileAlreadyExistsException exists) {
            return result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        } catch (IOException failure) {
            if (attempted) return uncertain(failure);
            throw failure;
        }
    }

    @Override
    public synchronized VfsResult createDirectory(Path path) throws IOException {
        ensureOpen();
        Path relative = relative(path);
        refresh();
        if (current.entries().containsKey(relative)) {
            return result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        }
        Path target = checked(relative, false);
        try {
            Files.createDirectory(target);
            return confirmed(() -> {
                VfsEntry entry = current.entries().get(relative);
                return entry != null && entry.kind() == VfsEntryKind.DIRECTORY;
            });
        } catch (FileAlreadyExistsException exists) {
            return result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        } catch (IOException failure) {
            return uncertain(failure);
        }
    }

    @Override
    public synchronized VfsResult move(Path source, Path destination, long expectedRevision)
            throws IOException {
        ensureOpen();
        Path from = relative(source), to = relative(destination);
        refresh();
        VfsResult invalid = validate(from, expectedRevision, null);
        if (invalid != null) return invalid;
        if (current.entries().containsKey(to))
            return result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        Path a = checked(from, true), b = checked(to, false);
        ScannedEntry expected = scanned.get(from);
        try {
            Files.move(a, b);
            for (var entry : current.entries().entrySet()) {
                if (entry.getKey().startsWith(from))
                    identityOverrides.put(
                            to.resolve(from.relativize(entry.getKey())),
                            new IdentityOverride(
                                    entry.getValue().id(),
                                    entry.getValue().kind(),
                                    entry.getValue().fileKey()));
            }
            try {
                return confirmed(() ->
                        !current.entries().containsKey(from) && same(expected, scanned.get(to)));
            } finally {
                identityOverrides.clear();
            }
        } catch (FileAlreadyExistsException exists) {
            return result(VfsStatus.ALREADY_EXISTS, "Destination exists");
        } catch (IOException failure) {
            return uncertain(failure);
        }
    }

    @Override
    public synchronized VfsResult delete(Path path, long expectedRevision) throws IOException {
        ensureOpen();
        Path relative = relative(path);
        refresh();
        VfsResult invalid = validate(relative, expectedRevision, null);
        if (invalid != null) return invalid;
        Path target = checked(relative, true);
        try {
            Files.delete(target);
            return confirmed(() -> !current.entries().containsKey(relative));
        } catch (IOException failure) {
            return uncertain(failure);
        }
    }

    private VfsResult validate(Path path, long revision, VfsEntryKind kind) {
        VfsEntry entry = current.entries().get(path);
        if (entry == null) return result(VfsStatus.NOT_FOUND, "Entry does not exist");
        if (entry.revision() != revision) return result(VfsStatus.CONFLICT, "Revision changed");
        if (kind != null && entry.kind() != kind)
            return result(VfsStatus.UNSUPPORTED, "Unsupported entry kind");
        return null;
    }

    private VfsResult confirmed(java.util.function.BooleanSupplier check) {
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

    private static boolean copyAccessAttributes(Path source, Path target) {
        try {
            var sourcePosix =
                    Files.getFileAttributeView(
                            source, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            var targetPosix =
                    Files.getFileAttributeView(
                            target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (sourcePosix != null && targetPosix != null) {
                var original = sourcePosix.readAttributes();
                var staged = targetPosix.readAttributes();
                targetPosix.setPermissions(original.permissions());
                if (!original.owner().equals(staged.owner()))
                    targetPosix.setOwner(original.owner());
                if (!original.group().equals(staged.group()))
                    targetPosix.setGroup(original.group());
            }
            var sourceAcl =
                    Files.getFileAttributeView(
                            source, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            var targetAcl =
                    Files.getFileAttributeView(
                            target, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (sourceAcl != null && targetAcl != null) {
                if (!sourceAcl.getOwner().equals(targetAcl.getOwner()))
                    targetAcl.setOwner(sourceAcl.getOwner());
                targetAcl.setAcl(sourceAcl.getAcl());
            }
            var sourceDos =
                    Files.getFileAttributeView(
                            source, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            var targetDos =
                    Files.getFileAttributeView(
                            target, DosFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (sourceDos != null && targetDos != null) {
                var flags = sourceDos.readAttributes();
                targetDos.setArchive(flags.isArchive());
                targetDos.setHidden(flags.isHidden());
                targetDos.setSystem(flags.isSystem());
                targetDos.setReadOnly(flags.isReadOnly());
            }
            return true;
        } catch (IOException | UnsupportedOperationException | SecurityException error) {
            return false;
        }
    }

    private boolean contentMatches(Path path, byte[] bytes) {
        ScannedEntry value = scanned.get(path);
        if (value == null || value.kind() != VfsEntryKind.FILE) return false;
        try {
            return Arrays.equals(
                    value.digest(), MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private VfsResult uncertain(IOException error) {
        clearCache();
        degrade("Mutation outcome uncertain: " + error.getMessage());
        return result(VfsStatus.UNCERTAIN, error.toString());
    }

    private VfsResult result(VfsStatus status, String message) {
        return new VfsResult(status, current, message);
    }

    private Path relative(Path path) {
        Objects.requireNonNull(path);
        if (path.getFileSystem() != root.getFileSystem()
                || path.getRoot() != null
                || path.isAbsolute()
                || path.toString().isEmpty()
                || !path.equals(path.normalize())
                || path.startsWith(".."))
            throw new IllegalArgumentException("Expected normalized relative path");
        return path;
    }

    private Path checked(Path relative, boolean allowLeafLink) throws IOException {
        validateRoot();
        Path cursor = root;
        int index = 0;
        for (Path component : relative) {
            cursor = cursor.resolve(component);
            index++;
            if (Files.isSymbolicLink(cursor)
                    && !(allowLeafLink && index == relative.getNameCount()))
                throw new IOException("Symbolic link traversal is not supported: " + relative);
        }
        return cursor;
    }

    private void validateRoot() throws IOException {
        BasicFileAttributes attrs =
                Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isDirectory()
                || attrs.isSymbolicLink()
                || (rootKey != null && !Objects.equals(rootKey, attrs.fileKey())))
            throw new IOException("VFS root was replaced or is not a directory");
    }

    private void removeCache(Path path) {
        byte[] removed = cache.remove(path);
        if (removed != null) cachedBytes -= removed.length;
    }

    private void clearCache() {
        cache.clear();
        cachedBytes = 0;
    }

    private void ensureOpen() {
        if (closed || closing) throw new IllegalStateException("VFS is closed");
    }

    synchronized void markObservationLoss(String detail) {
        watcherHealthy = false;
        degrade(detail);
    }

    synchronized void markWatcherReady() {
        watcherHealthy = true;
    }

    private synchronized void degrade(String detail) {
        if (closed) return;
        clearCache();
        current = new VfsSnapshot(++nextRevision, current.entries(), true);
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

    private void watchLoop() {
        while (!closed) {
            try (WatchService service = watchFactory.open()) {
                watchService = service;
                Map<WatchKey, Path> keys = new HashMap<>();
                registerDirectories(service, keys);
                markWatcherReady();
                refresh();
                long next =
                        System.nanoTime()
                                + TimeUnit.MILLISECONDS.toNanos(options.safetyScanMillis());
                while (!closed) {
                    WatchKey key = service.poll(250, TimeUnit.MILLISECONDS);
                    boolean reconcile = false;
                    boolean full = false;
                    Set<Path> dirty = new HashSet<>();
                    if (key != null) {
                        for (WatchEvent<?> event : key.pollEvents()) {
                            reconcile = true;
                            if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                                markObservationLoss("Filesystem watcher overflow");
                                full = true;
                            } else if (keys.get(key) != null
                                    && event.context() instanceof Path changed)
                                dirty.add(root.relativize(keys.get(key).resolve(changed)));
                            else full = true;
                        }
                        if (!key.reset()) {
                            keys.remove(key);
                            markObservationLoss("Filesystem watcher registration lost");
                            full = true;
                            reconcile = true;
                        }
                    }
                    if (reconcile || System.nanoTime() >= next) {
                        if (System.nanoTime() >= next) full = true;
                        registerDirectories(service, keys);
                        markWatcherReady();
                        reconcile(full, dirty);
                        next =
                                nextSafetyDeadline(
                                        next, System.nanoTime(), full, options.safetyScanMillis());
                    }
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            } catch (ClosedWatchServiceException stopped) {
                if (closed) return;
                markObservationLoss("Filesystem watcher closed unexpectedly");
            } catch (IOException | RuntimeException error) {
                if (!closed)
                    markObservationLoss("Filesystem watcher unavailable: " + error.getMessage());
            } finally {
                watchService = null;
            }
            try {
                refresh();
            } catch (IOException | IllegalStateException ignored) {
            }
            try {
                Thread.sleep(options.reconciliationMillis());
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    static long nextSafetyDeadline(long previous, long now, boolean full, long intervalMillis) {
        return full ? now + TimeUnit.MILLISECONDS.toNanos(intervalMillis) : previous;
    }

    private void registerDirectories(WatchService service, Map<WatchKey, Path> keys)
            throws IOException {
        Set<WatchKey> observed = new HashSet<>();
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                            throws IOException {
                        WatchKey key =
                                dir.register(
                                        service,
                                        StandardWatchEventKinds.ENTRY_CREATE,
                                        StandardWatchEventKinds.ENTRY_DELETE,
                                        StandardWatchEventKinds.ENTRY_MODIFY);
                        keys.put(key, dir);
                        observed.add(key);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException error)
                            throws IOException {
                        throw error;
                    }
                });
        for (WatchKey key : new HashSet<>(keys.keySet())) {
            if (!observed.contains(key)) {
                key.cancel();
                keys.remove(key);
            }
        }
    }

    @Override
    public void close() {
        closing = true;
        synchronized (this) {
            if (closed) return;
            closed = true;
            listeners.clear();
            clearCache();
            if (watchService != null)
                try {
                    watchService.close();
                } catch (IOException ignored) {
                }
        }
        watcher.interrupt();
        if (Thread.currentThread() != watcher)
            try {
                watcher.join(5000);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        delivery.shutdownNow();
    }
}
