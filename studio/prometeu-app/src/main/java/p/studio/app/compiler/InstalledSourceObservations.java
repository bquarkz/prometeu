package p.studio.app.compiler;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import p.studio.api.project.ProjectReference;

/** One worker per session reader, shared by every installed source tab. */
final class InstalledSourceObservations implements AutoCloseable {
    private final CompilerInstalledSourceVfs installed;
    private final Set<InstalledSourceObservation> observations = new HashSet<>();
    private final java.util.concurrent.ScheduledExecutorService executor =
            Executors.newSingleThreadScheduledExecutor(task -> {
                var thread = new Thread(task, "installed-source-observation");
                thread.setDaemon(true);
                return thread;
            });
    private boolean closed;
    private final java.util.concurrent.atomic.AtomicBoolean refreshQueued =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.Map<java.nio.file.Path, String> documents = new java.util.HashMap<>();

    InstalledSourceObservations(ProjectReference project) {
        installed = new CompilerInstalledSourceVfs(project);
        executor.scheduleWithFixedDelay(this::refresh, 0, 2, TimeUnit.SECONDS);
    }

    synchronized p.vfs.api.Vfs documentVfs() {
        if (closed) throw new IllegalStateException("Installed sources closed");
        return installed.vfs();
    }

    synchronized java.nio.file.Path registerDocument(String id) throws IOException {
        if (closed) throw new IOException("Installed sources closed");
        for (var entry : documents.entrySet()) {
            if (entry.getValue().equals(id)) return entry.getKey();
        }
        var path = installed.register(id);
        try {
            installed.refresh();
            if (!installed.vfs().snapshot().entries().containsKey(path))
                throw new IOException("Installed source unavailable");
            documents.put(path, id);
            return path;
        } catch (IOException | RuntimeException failure) {
            installed.release(id);
            throw failure;
        }
    }

    synchronized void releaseDocument(java.nio.file.Path path) {
        var id = documents.remove(path);
        if (id != null) installed.release(id);
    }

    synchronized AutoCloseable observe(String id, Runnable changed) {
        if (closed) return () -> {};
        var path = installed.register(id);
        var observation = new InstalledSourceObservation(id, path, changed, () -> remove(id, path));
        observations.add(observation);
        if (refreshQueued.compareAndSet(false, true)) {
            executor.execute(() -> {
                try {
                    refresh();
                } finally {
                    refreshQueued.set(false);
                }
            });
        }
        return () -> {
            synchronized (InstalledSourceObservations.this) {
                observations.remove(observation);
            }
            observation.close();
        };
    }

    private void remove(String id, java.nio.file.Path path) {
        installed.release(id);
    }

    java.util.Optional<p.vfs.impl.CatalogVfsRead> read(String id) throws IOException {
        var result = installed.read(id);
        if (result.isPresent()) {
            ArrayList<InstalledSourceObservation> active;
            synchronized (this) {
                active = new ArrayList<>(observations);
            }
            for (var observation : active) {
                if (observation.id.equals(id))
                    observation.update(result.orElseThrow().entry(), false);
            }
        }
        return result;
    }

    p.vfs.impl.CatalogVfsRead readForOpening(String id) throws IOException {
        installed.register(id);
        try {
            return read(id).orElseThrow(() -> new IOException("Catalogue member not found"));
        } finally {
            installed.release(id);
        }
    }

    boolean isCurrent(String id, p.studio.api.project.SourceRevision revision) {
        return installed.isCurrent(id, revision);
    }

    boolean publishIfCurrent(
            String id, p.studio.api.project.SourceRevision revision, Runnable publish) {
        return installed.publishIfCurrent(id, revision, publish);
    }

    private void refresh() {
        ArrayList<InstalledSourceObservation> active;
        synchronized (this) {
            if (closed || (observations.isEmpty() && documents.isEmpty())) return;
            active = new ArrayList<>(observations);
        }
        try {
            installed.refresh();
            for (var observation : active) {
                var snapshot = installed.vfs().snapshot();
                var entry = snapshot.entries().get(observation.path);
                if (entry != null) entry = installed.vfs().readWithEntry(observation.path).entry();
                observation.update(entry, snapshot.degraded());
            }
        } catch (IOException | RuntimeException unavailable) {
            for (var observation : active) observation.update(null, true);
        }
    }

    @Override
    public void close() {
        ArrayList<InstalledSourceObservation> active;
        synchronized (this) {
            if (closed) return;
            closed = true;
            active = new ArrayList<>(observations);
            observations.clear();
        }
        executor.shutdownNow();
        for (var observation : active) observation.close();
        installed.close();
    }
}
