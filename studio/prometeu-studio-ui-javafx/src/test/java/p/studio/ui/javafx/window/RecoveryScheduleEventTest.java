package p.studio.ui.javafx.window;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RecoveryScheduleEventTest {
    @TempDir Path temporary;

    @Test
    void recordingPreservesSessionGenerationAndMonotonicClockWithoutDesktop() throws Exception {
        var path = temporary.resolve("scheduler.jfr");
        long before = System.nanoTime();
        try (var recording = new Recording()) {
            recording.enable("p.studio.RecoverySchedule");
            recording.start();
            RecoveryScheduleEvent.emit(7, "timer-armed", 0, 123, true, false);
            RecoveryScheduleEvent.emit(7, "publish-end", 9, 123, false, true);
            recording.stop();
            recording.dump(path);
        }
        long after = System.nanoTime();
        var events =
                RecordingFile.readAllEvents(path).stream()
                        .filter(event ->
                                event.getEventType().getName().equals("p.studio.RecoverySchedule"))
                        .toList();
        assertEquals(2, events.size());
        var armed = events.getFirst();
        var published = events.getLast();
        assertEquals(7, armed.getLong("session"));
        assertEquals("timer-armed", armed.getString("phase"));
        assertEquals(123, armed.getLong("deadlineNs"));
        assertTrue(armed.getBoolean("changed"));
        assertFalse(armed.getBoolean("writing"));
        assertEquals(9, published.getLong("generation"));
        assertTrue(published.getBoolean("writing"));
        assertTrue(before <= armed.getLong("monotonicNs"));
        assertTrue(armed.getLong("monotonicNs") <= published.getLong("monotonicNs"));
        assertTrue(published.getLong("monotonicNs") <= after);
    }
}
