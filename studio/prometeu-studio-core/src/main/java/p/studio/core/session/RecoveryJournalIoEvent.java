package p.studio.core.session;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Successful journal API operations, not physical-device traffic or a durability receipt. */
@Name("p.studio.RecoveryJournalIo")
@Label("Studio recovery journal I/O")
@Category({"Studio", "Recovery"})
@StackTrace(false)
final class RecoveryJournalIoEvent extends Event {
    private static final EventType TYPE = EventType.getEventType(RecoveryJournalIoEvent.class);
    public long journal;
    public long monotonicNs;
    public String operation;
    public long bytes;

    static void emit(long journal, String operation, long bytes) {
        if (!TYPE.isEnabled()) return;
        var event = new RecoveryJournalIoEvent();
        event.journal = journal;
        event.monotonicNs = System.nanoTime();
        event.operation = operation;
        event.bytes = bytes;
        event.commit();
    }
}
