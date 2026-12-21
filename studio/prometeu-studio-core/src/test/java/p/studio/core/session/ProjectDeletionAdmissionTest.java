package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;
import p.vfs.impl.LocalVfs;

final class ProjectDeletionAdmissionTest {
    @TempDir Path temp;

    @Test
    void confirmedDeleteInvalidatesAllPreparedAdmissions() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var path = Files.writeString(root.resolve("source.pbs"), "source");
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var files = new ProjectSourceFileReader(root);
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectDocumentPublisher(vfs, files, "pbs"),
                                                ignored -> {})),
                                new TransactionalDraftStore(store))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            adapter.configureDraftPublication(store, files, "pbs");
            var request = new ProjectSourceReader.FileEntry("source.pbs");
            var observed =
                    (ProjectSourceReader.Snapshot) files.read("source.pbs", "pbs", () -> false);
            var first = (ProjectDocuments.Prepared) adapter.prepare(request, observed, () -> false);
            var second =
                    (ProjectDocuments.Prepared) adapter.prepare(request, observed, () -> false);
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.DeletePreview.class,
                            adapter.prepareDelete(request, () -> false));
            assertTrue(adapter.delete(preview, () -> false).success());
            assertFalse(Files.exists(path));
            assertThrows(IllegalStateException.class, () -> adapter.open(first));
            assertThrows(IllegalStateException.class, () -> adapter.open(second));
            first.close();
            second.close();
        }
    }

    @Test
    void promotionToEditorInvalidatesPreviewWithoutClosingSharedBinding() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var path = Files.writeString(root.resolve("source.pbs"), "source");
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var files = new ProjectSourceFileReader(root);
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectDocumentPublisher(vfs, files, "pbs"),
                                                ignored -> {})),
                                new TransactionalDraftStore(store))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            adapter.configureDraftPublication(store, files, "pbs");
            var request = new ProjectSourceReader.FileEntry("source.pbs");
            var observed =
                    (ProjectSourceReader.Snapshot) files.read("source.pbs", "pbs", () -> false);
            var first = (ProjectDocuments.Prepared) adapter.prepare(request, observed, () -> false);
            var second =
                    (ProjectDocuments.Prepared) adapter.prepare(request, observed, () -> false);
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.DeletePreview.class,
                            adapter.prepareDelete(request, () -> false));
            var editor = adapter.open(second);
            assertEquals(
                    ProjectDocuments.SaveStatus.STALE,
                    adapter.delete(preview, () -> false).status());
            assertTrue(editor.snapshot().available());
            assertEquals("source", editor.snapshot().text());
            assertEquals("source", Files.readString(path));
            first.close();
            assertTrue(editor.snapshot().available());
        }
    }
}
