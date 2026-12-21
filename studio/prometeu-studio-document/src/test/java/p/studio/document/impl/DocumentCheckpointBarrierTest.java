package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.api.DocumentPublisher;
import p.studio.document.api.Draft;
import p.studio.document.api.DraftStore;
import p.vfs.impl.LocalVfs;

final class DocumentCheckpointBarrierTest {
    @TempDir Path temporary;

    @Test
    void editDuringFlushAbortsCheckpointWithoutPublishing() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        DraftStore drafts =
                new DraftStore() {
                    public Optional<Draft> load(DocumentKey key) {
                        return Optional.empty();
                    }

                    public void save(DocumentKey key, Draft draft) {
                        entered.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS))
                                throw new IllegalStateException("timeout");
                        } catch (InterruptedException error) {
                            throw new IllegalStateException(error);
                        }
                    }

                    public void remove(DocumentKey key) {}
                };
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
                                drafts);
                var workers = Executors.newSingleThreadExecutor()) {
            var document = session.newDraft("project");
            assertTrue(document.replace(0, "first"));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var published = new AtomicBoolean();
            var checkpoint =
                    workers.submit(() ->
                            session.checkpoint(Map.of(document, 1L), () -> published.set(true)));
            assertTrue(document.replace(1, "second"));
            long editedStamp = DefaultDocumentSession.stateStamp(document);
            release.countDown();
            assertFalse(checkpoint.get(5, TimeUnit.SECONDS));
            assertFalse(published.get());
            assertTrue(session.checkpoint(Map.of(document, 2L), () -> published.set(true)));
            assertTrue(published.get());
            assertEquals(editedStamp, DefaultDocumentSession.stateStamp(document));
        } finally {
            release.countDown();
        }
    }
}
