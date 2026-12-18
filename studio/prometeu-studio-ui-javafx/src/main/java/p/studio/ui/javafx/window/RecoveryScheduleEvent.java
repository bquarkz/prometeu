package p.studio.ui.javafx.window;

import jdk.jfr.Category;
import jdk.jfr.Event;
import jdk.jfr.EventType;
import jdk.jfr.Label;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;

/** Monotonic scheduler observations; no document text or paths enter the recording. */
@Name("p.studio.RecoverySchedule")
@Label("Studio recovery scheduling")
@Category({"Studio", "Recovery"})
@StackTrace(false)
final class RecoveryScheduleEvent extends Event {
    private static final EventType TYPE = EventType.getEventType(RecoveryScheduleEvent.class);

    public long session;
    public String phase;
    public long monotonicNs;
    public long generation;
    public long deadlineNs;
    public boolean changed;
    public boolean writing;

    static void emit(
            long session,
            String phase,
            long generation,
            long deadlineNs,
            boolean changed,
            boolean writing) {
        if (!TYPE.isEnabled()) return;
        var event = new RecoveryScheduleEvent();
        event.session = session;
        event.phase = phase;
        event.monotonicNs = System.nanoTime();
        event.generation = generation;
        event.deadlineNs = deadlineNs;
        event.changed = changed;
        event.writing = writing;
        event.commit();
    }
}
