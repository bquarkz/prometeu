package p.vfs.api;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** A non-owning observation lease for validating a VFS analysis baseline. */
public final class VfsView implements AutoCloseable {
    private final Vfs filesystem;
    private final VfsObservation observation;
    private final AtomicBoolean closed = new AtomicBoolean();

    public VfsView(Vfs filesystem, Runnable changed) {
        this.filesystem = Objects.requireNonNull(filesystem);
        Objects.requireNonNull(changed);
        observation =
                filesystem.observe(event -> {
                    if (!closed.get()) changed.run();
                });
    }

    public VfsSnapshot baseline() {
        return observation.snapshot();
    }

    /** Checks the current snapshot as well as observation health, including after close. */
    public boolean isCurrent() {
        var baseline = baseline();
        var current = filesystem.snapshot();
        return !closed.get()
                && !baseline.degraded()
                && !current.degraded()
                && baseline.equals(current);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) observation.subscription().close();
    }
}
