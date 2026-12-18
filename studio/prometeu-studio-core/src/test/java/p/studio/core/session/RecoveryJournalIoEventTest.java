package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class RecoveryJournalIoEventTest {
    @TempDir Path temp;

    @EnabledOnOs(value = OS.MAC, disabledReason = "Current anchored recovery platform")
    @Test
    void countsStagingAndPredecessorBytesWithoutReplacingDurableReadback() throws Exception {
        Path project = Files.createDirectory(temp.resolve("project"));
        Path recording = temp.resolve("io.jfr");
        try (var jfr = new Recording()) {
            jfr.enable("p.studio.RecoveryJournalIo");
            jfr.start();
            try (var journal = new PrivateDocumentJournal(project, phase -> {})) {
                journal.publish(new byte[] {1, 2, 3});
                journal.publish(new byte[] {4, 5, 6, 7, 8});
                assertArrayEquals(new byte[] {4, 5, 6, 7, 8}, journal.read(100));
            }
            jfr.stop();
            jfr.dump(recording);
        }
        var events =
                RecordingFile.readAllEvents(recording).stream()
                        .filter(e ->
                                e.getEventType().getName().equals("p.studio.RecoveryJournalIo"))
                        .toList();
        assertEquals(
                8,
                events.stream()
                        .filter(e -> e.getString("operation").equals("stage-write"))
                        .mapToLong(e -> e.getLong("bytes"))
                        .sum());
        assertEquals(
                3,
                events.stream()
                        .filter(e -> e.getString("operation").equals("rollback-transfer"))
                        .mapToLong(e -> e.getLong("bytes"))
                        .sum());
        assertEquals(
                2,
                events.stream()
                        .filter(e -> e.getString("operation").equals("publish-rename"))
                        .count());
        assertEquals(
                2,
                events.stream()
                        .filter(e -> e.getString("operation").equals("stage-force"))
                        .count());
        assertTrue(
                events.stream()
                                .filter(e -> e.getString("operation").equals("directory-force"))
                                .count()
                        >= 3);
        assertEquals(1, events.stream().map(e -> e.getLong("journal")).distinct().count());
        assertTrue(events.stream().allMatch(e -> e.getLong("monotonicNs") > 0));
    }
}
