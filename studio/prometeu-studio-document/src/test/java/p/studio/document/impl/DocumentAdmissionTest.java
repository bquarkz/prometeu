package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.vfs.impl.LocalVfs;

final class DocumentAdmissionTest {
    @TempDir Path temporary;

    @Test
    void cancelledNewAdmissionReleasesOriginButExistingDocumentRemainsOpen() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("root"));
        Files.writeString(root.resolve("source.pbs"), "source");
        var releases = new AtomicInteger();
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "installed",
                                        new DocumentOrigin(
                                                vfs,
                                                true,
                                                null,
                                                path -> releases.incrementAndGet())),
                                new FileDraftStore(temporary.toRealPath().resolve("drafts")))) {
            var key = new DocumentKey("installed", Path.of("source.pbs"));
            var checks = new AtomicInteger();
            assertThrows(
                    CancellationException.class,
                    () -> session.openForAdmission(key, () -> checks.incrementAndGet() == 2));
            assertEquals(1, releases.get());
            var existing = session.open(key);
            checks.set(0);
            assertThrows(
                    CancellationException.class,
                    () -> session.openForAdmission(key, () -> checks.incrementAndGet() == 2));
            assertEquals(1, releases.get());
            assertFalse(existing.snapshot().closed());
            assertSame(existing, session.open(key));
        }
        assertEquals(2, releases.get());
    }
}
