package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.api.DocumentPublisher;
import p.vfs.impl.LocalVfs;

final class DocumentRelocationRetryTest {
    @TempDir Path temporary;

    @Test
    void retriesAdoptionWithoutRepeatingFilesystemMove() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.writeString(root.resolve("before.pbs"), "source");
        var recovery = new TransactionalRecoveryStore(temporary.toRealPath().resolve("recovery"));
        var drafts = new TransactionalDraftStore(recovery);
        var publisher =
                (DocumentPublisher)
                        Proxy.newProxyInstance(
                                DocumentPublisher.class.getClassLoader(),
                                new Class<?>[] {DocumentPublisher.class},
                                (proxy, method, args) -> {
                                    throw new AssertionError(method.getName());
                                });
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(vfs, false, publisher, path -> {})),
                                drafts)) {
            var before = new DocumentKey("project", Path.of("before.pbs"));
            var after = new DocumentKey("project", Path.of("after.pbs"));
            var document = session.open(before);
            session.beginRelocation(document);
            Files.move(root.resolve("before.pbs"), root.resolve("after.pbs"));
            var token = recovery.move(before, session.recoveryToken(before), after);
            var key = vfs.refresh().entries().get(after.path()).fileKey();
            assertFalse(session.adoptRelocation(document, after, token, "wrong-file-key"));
            assertTrue(document.snapshot().uncertain());
            assertThrows(IllegalStateException.class, () -> document.replace(0, "changed"));
            assertTrue(session.adoptRelocation(document, after, token, key));
            assertTrue(document.snapshot().uncertain());
            session.cancelRelocation(document);
            assertFalse(document.snapshot().uncertain());
            assertSame(document, session.open(after));
            assertFalse(Files.exists(root.resolve("before.pbs")));
            assertEquals("source", Files.readString(root.resolve("after.pbs")));
        }
    }
}
