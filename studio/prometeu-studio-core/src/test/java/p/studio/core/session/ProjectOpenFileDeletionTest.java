package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

final class ProjectOpenFileDeletionTest {
    @TempDir Path temporary;

    @Test
    void deletesOnlyConfirmedCleanOpenRevisionAndKeepsUndo() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.writeString(root.resolve("main.pbs"), "source");
        var recovery = new TransactionalRecoveryStore(temporary.toRealPath().resolve("recovery"));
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
                                                path -> {})),
                                new TransactionalDraftStore(recovery))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            adapter.configureDraftPublication(recovery, files, "pbs");
            var request = new ProjectSourceReader.FileEntry("main.pbs");
            var source = (ProjectSourceReader.Snapshot) files.read("main.pbs", "pbs", () -> false);
            var admission =
                    (ProjectDocuments.Prepared) adapter.prepare(request, source, () -> false);
            var editor = adapter.open(admission);
            var state = editor.snapshot();
            var tab =
                    new ProjectDocumentRecovery.Tab(
                            state.id(),
                            new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "main.pbs"),
                            state.revision(),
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
                                            new ProjectDocumentRecovery.Layout(
                                                    List.of(tab), state.id())))
                            .state());
            var preview =
                    (ProjectDocuments.DeletePreview) adapter.prepareDelete(request, () -> false);
            assertEquals(Optional.of(state.revision()), preview.openRevision());
            assertFalse(preview.dirty());
            var deleted = adapter.delete(preview, () -> false);
            assertEquals(ProjectDocuments.SaveStatus.SAVED, deleted.status());
            assertFalse(Files.exists(root.resolve("main.pbs")));
            assertFalse(editor.snapshot().available());
            assertTrue(RecoveryLayoutCodec.decodeLayout(recovery.layout()).tabs().isEmpty());
            assertEquals(
                    ProjectDocuments.SaveStatus.SAVED,
                    adapter.undo(deleted.undo().orElseThrow(), () -> false).status());
            assertEquals("source", Files.readString(root.resolve("main.pbs")));
        }
    }
}
