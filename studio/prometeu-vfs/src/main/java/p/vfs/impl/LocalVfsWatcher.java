package p.vfs.impl;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.TimeUnit;

final class LocalVfsWatcher {
    private final LocalVfs owner;
    private final Path root;
    private final LocalVfsOptions options;
    private final WatchFactory watchFactory;
    private final Thread thread;
    private volatile WatchService watchService;

    LocalVfsWatcher(LocalVfs owner, Path root, LocalVfsOptions options, WatchFactory watchFactory) {
        this.owner = owner;
        this.root = root;
        this.options = options;
        this.watchFactory = watchFactory;
        thread = new Thread(this::watchLoop, "vfs-watcher");
        thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    void closeService() {
        var service = watchService;
        if (service != null)
            try {
                service.close();
            } catch (IOException ignored) {
            }
    }

    void stop() {
        thread.interrupt();
        if (Thread.currentThread() != thread)
            try {
                thread.join(5000);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
    }

    private void watchLoop() {
        while (!owner.isClosed()) {
            try (WatchService service = watchFactory.open()) {
                watchService = service;
                Map<WatchKey, Path> keys = new HashMap<>();
                registerDirectories(service, keys);
                owner.markWatcherReady();
                owner.refresh();
                long next =
                        System.nanoTime()
                                + TimeUnit.MILLISECONDS.toNanos(options.safetyScanMillis());
                while (!owner.isClosed()) {
                    WatchKey key = service.poll(250, TimeUnit.MILLISECONDS);
                    boolean reconcile = false;
                    boolean full = false;
                    Set<Path> dirty = new HashSet<>();
                    if (key != null) {
                        for (WatchEvent<?> event : key.pollEvents()) {
                            if (event.kind() == StandardWatchEventKinds.OVERFLOW) {
                                reconcile = true;
                                owner.markObservationLoss("Filesystem watcher overflow");
                                full = true;
                            } else if (keys.get(key) != null
                                    && event.context() instanceof Path changed) {
                                var relative = root.relativize(keys.get(key).resolve(changed));
                                if (!options.excludes(relative)) {
                                    dirty.add(relative);
                                    reconcile = true;
                                }
                            } else {
                                full = true;
                                reconcile = true;
                            }
                        }
                        if (!key.reset()) {
                            keys.remove(key);
                            owner.markObservationLoss("Filesystem watcher registration lost");
                            full = true;
                            reconcile = true;
                        }
                    }
                    if (reconcile || System.nanoTime() >= next) {
                        if (System.nanoTime() >= next) full = true;
                        registerDirectories(service, keys);
                        owner.markWatcherReady();
                        owner.reconcile(full, dirty);
                        next =
                                nextSafetyDeadline(
                                        next, System.nanoTime(), full, options.safetyScanMillis());
                    }
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            } catch (ClosedWatchServiceException stopped) {
                if (owner.isClosed()) return;
                owner.markObservationLoss("Filesystem watcher closed unexpectedly");
            } catch (IOException | RuntimeException error) {
                if (!owner.isClosed())
                    owner.markObservationLoss(
                            "Filesystem watcher unavailable: " + error.getMessage());
            } finally {
                watchService = null;
            }
            try {
                owner.refresh();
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
                        if (options.excludes(root.relativize(dir)))
                            return FileVisitResult.SKIP_SUBTREE;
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
                        if (options.excludes(root.relativize(file)))
                            return FileVisitResult.CONTINUE;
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
}
