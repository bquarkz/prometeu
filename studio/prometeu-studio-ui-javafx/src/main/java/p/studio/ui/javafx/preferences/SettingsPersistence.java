package p.studio.ui.javafx.preferences;

import java.util.concurrent.*;
import p.studio.ui.javafx.appearance.PresentationSettings;

/** Coalesces changes and flushes the latest value on close, always outside the FX thread. */
public final class SettingsPersistence implements AutoCloseable {
    private final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "studio-ui-preferences"));
    private final SettingsStore store;
    private ScheduledFuture<?> pending;
    private PresentationSettings latest;
    private boolean closed;

    public SettingsPersistence(SettingsStore store) {
        this.store = store;
    }

    public synchronized void changed(PresentationSettings settings) {
        if (closed) return;
        latest = settings;
        if (pending != null) pending.cancel(false);
        pending = worker.schedule(() -> store.save(settings), 180, TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        if (pending != null) pending.cancel(false);
        if (latest != null) {
            var snapshot = latest;
            worker.execute(() -> store.save(snapshot));
        }
        worker.shutdown();
    }
}
