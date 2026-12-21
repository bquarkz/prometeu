package p.vfs.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

final class CatalogVfsHealthTest {
    @Test
    void revisionsTrackFailureAndRecoveryWithoutEntryChanges() throws Exception {
        var fail = new AtomicBoolean();
        try (var vfs =
                new CatalogVfs(() -> {
                    if (fail.get()) throw new IOException("unavailable");
                    return Map.of();
                })) {
            var before = vfs.refresh();
            fail.set(true);
            assertThrows(IOException.class, vfs::refresh);
            var degraded = vfs.snapshot();
            assertTrue(degraded.degraded());
            assertTrue(degraded.healthRevision() > before.healthRevision());
            fail.set(false);
            var recovered = vfs.refresh();
            assertFalse(recovered.degraded());
            assertTrue(recovered.healthRevision() > degraded.healthRevision());
            assertEquals(before.entries(), recovered.entries());
        }
    }
}
