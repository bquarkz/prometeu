package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;
import p.vfs.impl.LocalVfs;

final class ProjectUnavailableDraftTest {
    @TempDir Path temporary;

    @Test
    void deletedLocalSourceClosesEditorAndRetainsDraftForRecovery() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.writeString(root.resolve("main.pbs"), "source");
        var files = new ProjectSourceFileReader(root);
        var recovery = new TransactionalRecoveryStore(temporary.toRealPath().resolve("recovery"));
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
            var request = new ProjectSourceReader.FileEntry("main.pbs");
            var source = (ProjectSourceReader.Snapshot) files.read("main.pbs", "pbs", () -> false);
            var editor =
                    adapter.open(
                            (ProjectDocuments.Prepared)
                                    adapter.prepare(request, source, () -> false));
            var edited = editor.replace(0, 0, 6, "draft");
            id = edited.id();
            var tab =
                    new ProjectDocumentRecovery.Tab(
                            id,
                            new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "main.pbs"),
                            edited.revision(),
                            false,
                            0,
                            0,
                            0,
                            0);
            var journal = adapter.recovery().orElseThrow();
            assertEquals(
                    ProjectDocumentRecovery.State.DURABLE,
                    journal.publish(
                                    journal.capture(
                                            new ProjectDocumentRecovery.Layout(List.of(tab), id)))
                            .state());
            Files.delete(root.resolve("main.pbs"));
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (editor.snapshot().available() && System.nanoTime() < deadline) {
                session.reconcileAll().handle((value, error) -> null).join();
                if (editor.snapshot().available()) Thread.sleep(10);
            }
            assertFalse(editor.snapshot().available());
            assertEquals(
                    ProjectDocumentRecovery.State.DURABLE,
                    journal.publish(
                                    journal.capture(
                                            new ProjectDocumentRecovery.Layout(List.of(), null)))
                            .state());
            assertEquals(
                    id, RecoveryLayoutCodec.decodeLayout(recovery.layout()).tabs().getFirst().id());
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
            var editor = adapter.recovery().orElseThrow().restore().editors().get(id);
            assertNotNull(editor);
            assertTrue(editor.snapshot().available());
            assertEquals("draft", editor.snapshot().text());
            assertTrue(editor.recoveryConflict().isPresent());
        }
    }
}
