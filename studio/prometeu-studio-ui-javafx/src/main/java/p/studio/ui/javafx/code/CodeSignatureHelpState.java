package p.studio.ui.javafx.code;

import java.util.concurrent.atomic.AtomicBoolean;

/** Tracks the request generation independently of cooperative cancellation. */
final class CodeSignatureHelpState {
    private String text;
    private int start;
    private int end;
    private boolean pendingReturn;
    private long generation;
    private long observedContextGeneration = -1;
    private AtomicBoolean cancellation = new AtomicBoolean();

    void resetContext() {
        observedContextGeneration = -1;
    }

    boolean contextChanged(
            long contextGeneration, boolean acceptedCurrent, long requestContextGeneration) {
        if (contextGeneration <= observedContextGeneration) return false;
        observedContextGeneration = contextGeneration;
        return !acceptedCurrent && contextGeneration != requestContextGeneration;
    }

    void shown(String currentText, int from, int to) {
        if (text == null || !text.equals(currentText) || from < start || to > end) {
            text = currentText;
            start = from;
            end = to;
        }
        pendingReturn = false;
    }

    void changed(String currentText) {
        if (text == null || text.equals(currentText)) return;
        int prefix = 0;
        int limit = Math.min(text.length(), currentText.length());
        while (prefix < limit && text.charAt(prefix) == currentText.charAt(prefix)) prefix++;
        int oldEnd = text.length();
        int newEnd = currentText.length();
        while (oldEnd > prefix
                && newEnd > prefix
                && text.charAt(oldEnd - 1) == currentText.charAt(newEnd - 1)) {
            oldEnd--;
            newEnd--;
        }
        if (prefix < start || oldEnd > end) {
            text = null;
            pendingReturn = false;
        } else {
            end += newEnd - oldEnd;
            text = currentText;
        }
    }

    void empty() {
        pendingReturn = text != null;
    }

    boolean resumeOnCaretMove(int offset) {
        if (!pendingReturn) return false;
        if (offset >= start && offset <= end) return true;
        text = null;
        pendingReturn = false;
        return false;
    }

    void endSession() {
        text = null;
        pendingReturn = false;
        invalidate();
    }

    void invalidate() {
        cancellation.set(true);
        generation++;
    }

    Request next() {
        cancellation = new AtomicBoolean();
        return new Request(generation, cancellation);
    }

    boolean isCurrent(Request request) {
        return request.generation() == generation && !request.cancelled().get();
    }

    record Request(long generation, AtomicBoolean cancelled) {}
}
