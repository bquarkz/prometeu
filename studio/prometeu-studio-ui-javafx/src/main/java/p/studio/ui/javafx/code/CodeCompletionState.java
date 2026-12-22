package p.studio.ui.javafx.code;

import p.studio.language.api.HighlightSnapshot;

/** Keeps permission to apply a result separate from the current input intent. */
final class CodeCompletionState {
    private long intent;
    private long contextGeneration;
    private HighlightSnapshot accepted;
    private Long waitingForGeneration;
    private long waitDeadline;

    long intent() {
        return intent;
    }

    void nextIntent() {
        intent++;
        accepted = null;
        waitingForGeneration = null;
        waitDeadline = 0;
    }

    long remainingWait(long now, long timeout) {
        if (waitDeadline == 0) waitDeadline = now + timeout;
        return Math.max(0, waitDeadline - now);
    }

    void waitFor(long generation) {
        waitingForGeneration = generation;
    }

    boolean resumeIfChanged(long generation) {
        if (waitingForGeneration == null || waitingForGeneration == generation) return false;
        waitingForGeneration = null;
        return true;
    }

    boolean retryAtExpiry(long generation) {
        return resumeIfChanged(generation);
    }

    void stopWaiting() {
        waitingForGeneration = null;
        waitDeadline = 0;
    }

    long replaceContext() {
        return ++contextGeneration;
    }

    boolean contextChanged(long generation, boolean acceptedCurrent) {
        if (generation != contextGeneration || acceptedCurrent) return false;
        accepted = null;
        return true;
    }

    void invalidate() {
        accepted = null;
    }

    boolean publish(long expectedIntent, HighlightSnapshot snapshot) {
        if (intent != expectedIntent) return false;
        accepted = snapshot;
        return true;
    }

    HighlightSnapshot accepted() {
        return accepted;
    }
}
