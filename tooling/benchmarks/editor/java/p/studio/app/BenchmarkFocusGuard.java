package p.studio.app;

/** Irreversible session stop, including transient focus loss between dispatches. */
final class BenchmarkFocusGuard {
    private Object expectedOwner;
    private boolean armed;
    private boolean initialSetupClaimed;
    private long stoppedAt;
    private String reason = "";

    synchronized boolean claimInitialSetup() {
        if (armed || stoppedAt != 0 || initialSetupClaimed) return false;
        initialSetupClaimed = true;
        return true;
    }

    synchronized void arm(Object owner, boolean stageFocused, Object actualOwner, long now) {
        if (stoppedAt != 0) throw new IllegalStateException("Session already stopped: " + reason);
        if (owner == null) throw new IllegalArgumentException("Expected editor required");
        initialSetupClaimed = true;
        expectedOwner = owner;
        armed = true;
        observe(stageFocused, actualOwner, now);
    }

    synchronized void observe(boolean stageFocused, Object owner, long now) {
        if (armed && stoppedAt == 0 && (!stageFocused || owner != expectedOwner)) {
            stoppedAt = now;
            reason = stageFocused ? "editor_focus_lost" : "stage_focus_lost";
        }
    }

    synchronized boolean canDispatch(boolean stageFocused, Object owner, long now) {
        observe(stageFocused, owner, now);
        return armed && stoppedAt == 0;
    }

    synchronized void disarm() { armed = false; }
    synchronized boolean stopped() { return stoppedAt != 0; }
    synchronized long stoppedAt() { return stoppedAt; }
    synchronized String reason() { return reason; }
}
