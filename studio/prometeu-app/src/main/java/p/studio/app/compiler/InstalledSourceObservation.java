package p.studio.app.compiler;

import java.nio.file.Path;
import java.util.Objects;

/** A single installed-source listener, closed independently of the session. */
final class InstalledSourceObservation implements AutoCloseable {
    final String id;
    final Path path;
    private final Runnable changed;
    private final Runnable dispose;
    private boolean closed;
    private boolean initialized;
    private p.vfs.api.VfsEntry previous;
    private boolean degraded;

    InstalledSourceObservation(String id, Path path, Runnable changed, Runnable dispose) {
        this.id = id;
        this.path = path;
        this.changed = Objects.requireNonNull(changed);
        this.dispose = dispose;
    }

    synchronized void update(p.vfs.api.VfsEntry entry, boolean unavailable) {
        if (entry != null && previous != null && entry.revision() < previous.revision()) return;
        if (!initialized || !Objects.equals(previous, entry) || degraded != unavailable) {
            initialized = true;
            previous = entry;
            degraded = unavailable;
            signal();
        }
    }

    synchronized void signal() {
        if (!closed) {
            try {
                changed.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        dispose.run();
    }
}
