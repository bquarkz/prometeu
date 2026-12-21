package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;
import p.vfs.impl.LocalVfs;

final class ProjectRecoveryAdapterTest {
    @TempDir Path temporary;

    @Test
    void statusDoesNotWaitForRecoveryPublicationLock() throws Exception {
        var recovery = new ProjectRecoveryAdapter(null, null, null, null, "pbs");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var publication =
                    workers.submit(() -> {
                        synchronized (recovery) {
                            entered.countDown();
                            release.await();
                        }
                        return null;
                    });
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var status = workers.submit(recovery::status);
                assertEquals(
                        ProjectDocumentRecovery.State.IDLE,
                        status.get(5, TimeUnit.SECONDS).state());
            } finally {
                release.countDown();
            }
            publication.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void restoresDraftAndRetiresOnlyConfirmedRevision() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var recovery = new TransactionalRecoveryStore(temporary.toRealPath().resolve("recovery"));
        var files = new ProjectSourceFileReader(root);
        String id;
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectDocumentPublisher(vfs, files, "pbs"),
                                                path -> {})),
                                new TransactionalDraftStore(recovery))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            adapter.configureDraftPublication(recovery, files, "pbs");
            var editor = adapter.createDraft();
            var edited = editor.replace(0, 0, 0, "draft");
            id = edited.id();
            var layout =
                    new ProjectDocumentRecovery.Layout(
                            List.of(
                                    new ProjectDocumentRecovery.Tab(
                                            id, null, edited.revision(), false, 0, 0, 0, 0)),
                            id);
            var journal = adapter.recovery().orElseThrow();
            assertEquals(
                    ProjectDocumentRecovery.State.DURABLE,
                    journal.publish(journal.capture(layout)).state());
        }
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectDocumentPublisher(vfs, files, "pbs"),
                                                path -> {})),
                                new TransactionalDraftStore(recovery))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            adapter.configureDraftPublication(recovery, files, "pbs");
            var journal = adapter.recovery().orElseThrow();
            var startup = journal.restore();
            var editor = startup.editors().get(id);
            assertNotNull(editor);
            assertEquals("draft", editor.snapshot().text());
            var empty = new ProjectDocumentRecovery.Layout(List.of(), null);
            assertEquals(
                    ProjectDocumentRecovery.State.DEGRADED,
                    journal.discard(empty, Map.of(id, 0)).state());
            assertEquals("draft", editor.snapshot().text());
            assertEquals(
                    ProjectDocumentRecovery.State.DURABLE,
                    journal.discard(empty, Map.of(id, 1)).state());
            assertFalse(editor.snapshot().available());
            assertTrue(recovery.list().isEmpty());
        }
    }
}
