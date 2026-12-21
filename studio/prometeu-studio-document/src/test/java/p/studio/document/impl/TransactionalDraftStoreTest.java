package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.Draft;

final class TransactionalDraftStoreTest {
    @TempDir Path temporary;

    @BeforeEach
    void canonicalize() throws Exception {
        temporary = temporary.toRealPath();
    }

    @Test
    void movingDraftTransfersItsIncarnationAndRemovalPreservesLayout() throws Exception {
        var recovery = new TransactionalRecoveryStore(temporary.resolve("recovery"));
        var store = new TransactionalDraftStore(recovery);
        var source = new DocumentKey("draft", Path.of("one"));
        var destination = new DocumentKey("project", Path.of("main.pbs"));
        store.save(source, new Draft("content", new byte[0], null, null));
        var snapshot = recovery.snapshot();
        store.move(source, destination, snapshot.revision(), new byte[] {42});
        assertArrayEquals(new byte[] {42}, recovery.layout());
        assertTrue(recovery.load(source).isEmpty());
        assertEquals("content", recovery.load(destination).orElseThrow().text());
        store.remove(destination);
        assertTrue(recovery.load(destination).isEmpty());
        assertArrayEquals(new byte[] {42}, recovery.layout());
    }
}
