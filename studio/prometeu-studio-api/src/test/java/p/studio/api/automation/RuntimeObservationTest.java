package p.studio.api.automation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class RuntimeObservationTest {
    @Test
    void legacySnapshotsDoNotInventNativeAbsenceOrCleanupCompletion() {
        var snapshot =
                new AutomationSnapshot(
                        Path.of("."),
                        ControlState.AGENT_WORKING,
                        false,
                        false,
                        0,
                        null,
                        null,
                        null,
                        false,
                        List.of(),
                        List.of());
        assertEquals(
                RuntimeObservation.Lifecycle.UNKNOWN, snapshot.runtimeObservation().lifecycle());
        assertNull(snapshot.controlObservation());
    }

    @Test
    void snapshotsAreDeeplyImmutableAndResetDoesNotRewritePriorProgressOrFrame() {
        var nativeState = new LinkedHashMap<String, Object>();
        nativeState.put("status", "paused");
        var finished =
                RuntimeObservation.unknown("session", "build")
                        .transition(
                                RuntimeObservation.Lifecycle.BOOTED,
                                "boot",
                                Map.of("state", nativeState))
                        .withProgress(new TrackedOperation.Progress(3L, 3L))
                        .withCapture(
                                new CanonicalCapture(
                                        "session", "build", 3, 91, 1, 1, 1, new byte[] {1}));
        nativeState.put("status", "changed");
        var reset = finished.transition(RuntimeObservation.Lifecycle.UNBOOTED, "reset", Map.of());
        assertEquals(3L, finished.progress().completedFrames());
        assertNotNull(finished.lastFrame());
        assertFalse(finished.captureStale());
        assertTrue(reset.captureStale());
        assertNull(reset.lastFrame());
        assertNull(reset.progress().completedFrames());
        assertEquals("paused", ((Map<?, ?>) finished.nativeDetails().get("state")).get("status"));
        assertThrows(UnsupportedOperationException.class, () -> finished.nativeDetails().clear());
        assertTrue(reset.recovery().stream().anyMatch(action -> action.action().equals("boot")));
        assertTrue(
                reset.recovery().stream().noneMatch(RuntimeObservation.RecoveryAction::automatic));
    }

    @Test
    void lostSessionRetainsOnlyKnownProgressAndLookupNeverSuggestsReplay() {
        var before =
                RuntimeObservation.unknown("session", "build")
                        .withProgress(new TrackedOperation.Progress(60L, null));
        var lost =
                before.transition(RuntimeObservation.Lifecycle.LOST, "process_supervisor", Map.of())
                        .withContext(Map.of("clientRequestId", "original"));
        assertNull(lost.progress().completedFrames());
        assertEquals(
                Set.of("new_session", "lookup_operation"),
                lost.recovery().stream()
                        .map(RuntimeObservation.RecoveryAction::action)
                        .collect(Collectors.toSet()));
        assertEquals(2, lost.withContext(Map.of("clientRequestId", "original")).recovery().size());
        assertThrows(
                IllegalArgumentException.class,
                () -> new RuntimeObservation.RecoveryAction("advance", List.of(), true));
    }
}
