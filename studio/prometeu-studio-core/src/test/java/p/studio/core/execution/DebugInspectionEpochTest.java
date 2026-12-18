package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

final class DebugInspectionEpochTest {
    @Test
    void rejectsRepliesAfterFrameSelectionResumeAndNewSession() {
        var epoch = new DebugInspectionEpoch();
        epoch.begin("run-1", "image-1");
        assertThrows(IllegalStateException.class, epoch::token);
        epoch.paused();
        var first = epoch.token();
        assertTrue(epoch.isCurrent(first));
        epoch.selectFrame();
        assertFalse(epoch.isCurrent(first));
        var second = epoch.token();
        epoch.selectFrame(); // Returning to the original frame must not revive its reply.
        assertFalse(epoch.isCurrent(first));
        assertFalse(epoch.isCurrent(second));
        var third = epoch.token();
        epoch.invalidate();
        assertFalse(epoch.isCurrent(third));
        epoch.paused();
        assertFalse(epoch.isCurrent(third));
        var fourth = epoch.token();
        epoch.begin("run-2", "image-1");
        epoch.paused();
        assertFalse(epoch.isCurrent(fourth));
    }
}
