package p.studio.ui.javafx.code;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import p.studio.language.api.SignatureHelpReason;

class CodeSignatureHelpStateTest {
    @Test
    void invalidationCancelsAndRejectsLateResponses() {
        var state = new CodeSignatureHelpState();
        var old = state.next();
        assertTrue(state.isCurrent(old));
        state.invalidate();
        assertTrue(old.cancelled().get());
        var current = state.next();
        assertTrue(state.isCurrent(current));
        // A provider can ignore cancellation; its result must still be rejected.
        old.cancelled().set(false);
        assertFalse(state.isCurrent(old));
        state.invalidate();
        assertFalse(state.isCurrent(current));
    }

    @Test
    void pendingReturnIsBoundedByOuterCallAndTracksInnerEdits() {
        var state = new CodeSignatureHelpState();
        state.shown("outer()", 5, 6);
        state.changed("outer(inner())");
        state.empty();
        assertTrue(state.resumeOnCaretMove(11));
        assertTrue(state.resumeOnCaretMove(12));
        assertTrue(state.resumeOnCaretMove(13));
        assertFalse(state.resumeOnCaretMove(14));
        assertFalse(state.resumeOnCaretMove(6));
    }

    @Test
    void editsOutsideTheCallDiscardTheBoundary() {
        var state = new CodeSignatureHelpState();
        state.shown("outer()", 5, 6);
        state.changed("xouter()");
        state.empty();
        assertFalse(state.resumeOnCaretMove(7));
    }

    @Test
    void contextNotificationsAreCoalescedAndDoNotCancelCurrentCaptures() {
        var state = new CodeSignatureHelpState();
        assertTrue(state.contextChanged(1, false, 0));
        assertFalse(state.contextChanged(1, false, -1));
        assertFalse(state.contextChanged(2, false, 2));
        assertFalse(state.contextChanged(3, true, -1));
        assertTrue(state.contextChanged(4, false, -1));
        state.resetContext();
        assertTrue(state.contextChanged(1, false, -1));
    }

    @Test
    void feedbackIsLimitedToExplicitRequests() {
        assertTrue(CodeSignatureHelp.showFeedback(SignatureHelpReason.EXPLICIT));
        assertFalse(CodeSignatureHelp.showFeedback(SignatureHelpReason.AUTOMATIC));
        assertFalse(CodeSignatureHelp.showFeedback(SignatureHelpReason.UPDATE));
    }
}
