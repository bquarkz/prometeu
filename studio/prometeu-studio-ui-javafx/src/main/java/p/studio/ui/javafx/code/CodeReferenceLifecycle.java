package p.studio.ui.javafx.code;

import java.util.concurrent.atomic.AtomicBoolean;

/** Admission gate shared by the search worker and the JavaFX publication path. */
final class CodeReferenceLifecycle {
    private final AtomicBoolean cancelled = new AtomicBoolean();

    void cancel() {
        cancelled.set(true);
    }

    boolean cancelled() {
        return cancelled.get();
    }

    boolean current(
            boolean sameRequest, boolean visible, boolean allowed, boolean snapshotCurrent) {
        return sameRequest && !cancelled() && visible && allowed && snapshotCurrent;
    }
}
