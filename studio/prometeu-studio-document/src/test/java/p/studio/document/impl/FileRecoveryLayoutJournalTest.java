package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.document.api.DocumentKey;

class FileRecoveryLayoutJournalTest {
    @TempDir Path temp;

    @Test
    void restoresLayoutAndDiscardTogetherAndRejectsStaleRevision() throws Exception {
        var root = temp.toRealPath().resolve("journal");
        var journal = new FileRecoveryLayoutJournal(root);
        var key = new DocumentKey("project", Path.of("a.pbs"));
        journal.commit(0, new byte[] {1, 2}, Set.of(key));
        var restored = new FileRecoveryLayoutJournal(root).load();
        assertEquals(1, restored.revision());
        assertArrayEquals(new byte[] {1, 2}, restored.layout());
        assertEquals(Set.of(key), restored.discarded());
        assertThrows(IOException.class, () -> journal.commit(0, new byte[0], Set.of()));
        assertEquals(Set.of(key), journal.load().discarded());
    }
}
