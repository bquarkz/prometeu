package p.studio.core.execution;

import java.util.Objects;

/** Tracks the lifetime of asynchronous inspection replies within one Play session. */
final class DebugInspectionEpoch {
    record Token(String runId, String programSha256, long pause, long selection) {}

    private String runId;
    private String programSha256;
    private long pause;
    private long selection;
    private boolean paused;

    synchronized void begin(String runId, String programSha256) {
        this.runId = Objects.requireNonNull(runId);
        this.programSha256 = Objects.requireNonNull(programSha256);
        pause++;
        selection++;
        paused = false;
    }

    synchronized void paused() {
        if (runId == null) throw new IllegalStateException("No Play session");
        pause++;
        selection++;
        paused = true;
    }

    synchronized void selectFrame() {
        if (!paused) throw new IllegalStateException("Runtime is not paused");
        selection++;
    }

    synchronized void invalidate() {
        paused = false;
        pause++;
        selection++;
    }

    synchronized Token token() {
        if (!paused) throw new IllegalStateException("Runtime is not paused");
        return new Token(runId, programSha256, pause, selection);
    }

    synchronized boolean isCurrent(Token token) {
        return paused
                && token != null
                && token.equals(new Token(runId, programSha256, pause, selection));
    }
}
