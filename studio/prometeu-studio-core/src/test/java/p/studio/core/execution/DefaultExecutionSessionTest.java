package p.studio.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import p.studio.api.execution.ExecutionLogSeverity;
import p.studio.api.execution.ExecutionLogSource;
import p.studio.api.execution.ExecutionSnapshot;
import p.studio.api.execution.ExecutionState;
import p.studio.api.shipper.ShipperLogEntry;
import p.studio.api.shipper.ShipperLogSeverity;
import p.studio.api.shipper.ShipperLogSource;

final class DefaultExecutionSessionTest {
    @Test
    void enforcesStateMachineAndPreservesLogIdentity() {
        final var session = new DefaultExecutionSession();
        final Instant now = Instant.parse("2026-04-06T10:15:30Z");
        assertEquals(ExecutionState.IDLE, session.snapshot().state());
        assertThrows(IllegalStateException.class, session::transitionToRunning);

        session.beginPreparationCycle();
        session.appendShipperLog(
                new ShipperLogEntry(
                        ShipperLogSource.BUILD, ShipperLogSeverity.INFO, "Compiler started", now));
        session.appendRuntimeLog(ExecutionLogSeverity.ERROR, "Runtime failed", now.plusSeconds(1));
        session.transitionToPrepareFailed();

        assertEquals(ExecutionState.PREPARE_FAILED, session.snapshot().state());
        assertEquals(ExecutionLogSource.BUILD, session.snapshot().logs().get(0).source());
        assertEquals(ExecutionLogSource.RUNTIME, session.snapshot().logs().get(1).source());
        assertEquals(2L, session.snapshot().logs().get(1).sequence());
    }

    @Test
    void publishesImmutableSnapshotsAndCanUnsubscribe() {
        final var session = new DefaultExecutionSession();
        final ArrayList<ExecutionSnapshot> snapshots = new ArrayList<>();
        final var subscription = session.subscribe(snapshots::add);
        session.beginPreparationCycle();
        subscription.close();
        session.transitionToPrepareFailed();
        assertEquals(2, snapshots.size());
        assertEquals(ExecutionState.IDLE, snapshots.getFirst().state());
        assertEquals(ExecutionState.PREPARING, snapshots.getLast().state());
    }
}
