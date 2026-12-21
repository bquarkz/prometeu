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
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;

final class ProjectFileDeletionCompatibilityTest {
    @TempDir Path temp;

    @Test
    void foreignPreviewsCancellationAndSameBytesReplacementCannotDelete() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var path = Files.writeString(root.resolve("source.pbs"), "same");
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        try (var firstSession =
                        new DefaultDocumentSession(Map.of(), new TransactionalDraftStore(store));
                var otherSession =
                        new DefaultDocumentSession(Map.of(), new TransactionalDraftStore(store))) {
            var files = new ProjectSourceFileReader(root);
            var first = new ProjectFileDeletion(firstSession, store, files);
            var other = new ProjectFileDeletion(otherSession, store, files);
            var request = new ProjectSourceReader.FileEntry("source.pbs");
            var preview = (ProjectDocuments.DeletePreview) first.prepare(request, () -> false);
            assertEquals(
                    ProjectDocuments.SaveStatus.STALE, other.delete(preview, () -> false).status());
            assertEquals(
                    ProjectDocuments.SaveStatus.CANCELLED,
                    first.delete(preview, () -> true).status());
            assertEquals("same", Files.readString(path));
            Files.move(path, root.resolve("retired.pbs"));
            Files.writeString(path, "same");
            assertEquals(
                    ProjectDocuments.SaveStatus.CONFLICT,
                    first.delete(preview, () -> false).status());
            assertEquals("same", Files.readString(path));
        }
    }

    @Test
    void undoCannotReplaceAFileCreatedAfterDeletion() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var path = Files.writeString(root.resolve("source.pbs"), "original");
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        try (var session =
                new DefaultDocumentSession(Map.of(), new TransactionalDraftStore(store))) {
            var deletion =
                    new ProjectFileDeletion(session, store, new ProjectSourceFileReader(root));
            var request = new ProjectSourceReader.FileEntry("source.pbs");
            var preview = (ProjectDocuments.DeletePreview) deletion.prepare(request, () -> false);
            var removed = deletion.delete(preview, () -> false);
            assertTrue(removed.success());
            var undo = removed.undo().orElseThrow();
            Files.writeString(path, "external");
            assertEquals(
                    ProjectDocuments.SaveStatus.CONFLICT,
                    deletion.undo(undo, () -> false).status());
            assertEquals("external", Files.readString(path));
            Files.delete(path);
            assertTrue(deletion.undo(undo, () -> false).success());
            assertEquals("original", Files.readString(path));
        }
    }
}
