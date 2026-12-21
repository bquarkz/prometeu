package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;
import p.vfs.impl.LocalVfs;

final class ProjectOpenDirtyMoveTest {
    @TempDir Path temporary;

    @Test
    void moveAndUndoPreserveDirtyDocumentAndRecovery() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.writeString(root.resolve("source.pbs"), "source");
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
            var request = new ProjectSourceReader.FileEntry("source.pbs");
            var observed =
                    (ProjectSourceReader.Snapshot) files.read("source.pbs", "pbs", () -> false);
            var editor =
                    adapter.open(
                            (ProjectDocuments.Prepared)
                                    adapter.prepare(request, observed, () -> false));
            editor.replace(editor.snapshot().revision(), 0, 6, "draft");
            var id = editor.snapshot().id();
            var layout =
                    new ProjectDocumentRecovery.Layout(
                            List.of(
                                    new ProjectDocumentRecovery.Tab(
                                            id,
                                            new CodeDocumentRef(
                                                    CodeDocumentRef.Kind.FILE, "source.pbs"),
                                            editor.snapshot().revision(),
                                            false,
                                            0,
                                            0,
                                            0,
                                            0)),
                            id);
            var journal = adapter.recovery().orElseThrow();
            assertEquals(
                    ProjectDocumentRecovery.State.DURABLE,
                    journal.publish(journal.capture(layout)).state());
            var preview =
                    (ProjectDocuments.MovePreview)
                            adapter.prepareMove(request, "destination.pbs", () -> false);
            assertTrue(preview.dirty());
            var moved = adapter.move(preview, () -> false);
            assertEquals(ProjectDocuments.SaveStatus.SAVED, moved.status());
            assertEquals("destination.pbs", editor.snapshot().path());
            assertEquals("draft", editor.snapshot().text());
            assertTrue(editor.snapshot().dirty());
            assertTrue(
                    recovery.list()
                            .contains(new DocumentKey("project", Path.of("destination.pbs"))));
            assertEquals(
                    "destination.pbs",
                    RecoveryLayoutCodec.decodeLayout(recovery.layout())
                            .tabs()
                            .getFirst()
                            .source()
                            .value());
            assertTrue(recovery.fileIntents().isEmpty());
            var restored = adapter.undo(moved.undo().orElseThrow(), () -> false);
            assertEquals(ProjectDocuments.SaveStatus.SAVED, restored.status());
            assertEquals("source.pbs", editor.snapshot().path());
            assertEquals("draft", editor.snapshot().text());
            assertTrue(editor.snapshot().dirty());
            assertEquals(
                    "source.pbs",
                    RecoveryLayoutCodec.decodeLayout(recovery.layout())
                            .tabs()
                            .getFirst()
                            .source()
                            .value());
            assertEquals("source", Files.readString(root.resolve("source.pbs")));
        }
    }
}
