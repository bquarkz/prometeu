package p.studio.app;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BenchmarkFocusGuardTest {
    @Test void initialAcquisitionCanNeverBecomeRecoveryAfterArming() {
        var editor = new Object();
        var guard = new BenchmarkFocusGuard();
        assertTrue(guard.claimInitialSetup());
        assertFalse(guard.claimInitialSetup());
        guard.arm(editor, true, editor, 1);
        assertFalse(guard.claimInitialSetup());
        guard.disarm();
        assertFalse(guard.claimInitialSetup());
        guard.arm(editor, true, editor, 2);
        guard.observe(false, editor, 3);
        guard.disarm();
        assertFalse(guard.claimInitialSetup());
        assertFalse(guard.canDispatch(true, editor, 4));
    }

    @Test void transientEditorLossCannotBeRecoveredToSendAnotherKey() {
        var editor = new Object();
        var guard = new BenchmarkFocusGuard();
        guard.arm(editor, true, editor, 1);
        assertTrue(guard.canDispatch(true, editor, 2));
        guard.observe(true, new Object(), 3);
        guard.observe(true, editor, 4);
        assertFalse(guard.canDispatch(true, editor, 5));
        guard.disarm();
        assertThrows(IllegalStateException.class, () -> guard.arm(editor, true, editor, 6));
        assertEquals(3, guard.stoppedAt());
        assertEquals("editor_focus_lost", guard.reason());
    }

    @Test void stageLossDuringGapStopsEvenAfterStageReturns() {
        var editor = new Object();
        var guard = new BenchmarkFocusGuard();
        guard.arm(editor, true, editor, 1);
        guard.observe(false, editor, 10);
        assertFalse(guard.canDispatch(true, editor, 20));
        assertEquals("stage_focus_lost", guard.reason());
        assertEquals(10, guard.stoppedAt());
    }

    @Test void setupFocusChangesAreAllowedOnlyBeforeArming() {
        var editor = new Object();
        var guard = new BenchmarkFocusGuard();
        assertFalse(guard.canDispatch(true, editor, 1));
        guard.observe(false, null, 2);
        guard.arm(editor, true, editor, 3);
        assertTrue(guard.canDispatch(true, editor, 4));
        guard.disarm();
        guard.observe(false, null, 5);
        assertFalse(guard.stopped());
    }
}
