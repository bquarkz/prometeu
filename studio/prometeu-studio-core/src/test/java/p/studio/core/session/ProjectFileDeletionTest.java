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

class ProjectFileDeletionTest {
    @TempDir Path temp;

    @Test
    void refusesChangedPreviewAndRestoresExactDeletedFile() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var path = Files.writeString(root.resolve("source.pbs"), "original");
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var session = new DefaultDocumentSession(Map.of(), new TransactionalDraftStore(store));
        var deletion = new ProjectFileDeletion(session, store, new ProjectSourceFileReader(root));
        var request = new ProjectSourceReader.FileEntry("source.pbs");
        var stale = (ProjectDocuments.DeletePreview) deletion.prepare(request, () -> false);
        Files.writeString(path, "changed");
        assertEquals(
                ProjectDocuments.SaveStatus.CONFLICT, deletion.delete(stale, () -> false).status());
        assertEquals("changed", Files.readString(path));
        var preview = (ProjectDocuments.DeletePreview) deletion.prepare(request, () -> false);
        var removed = deletion.delete(preview, () -> false);
        assertEquals(ProjectDocuments.SaveStatus.SAVED, removed.status());
        assertFalse(Files.exists(path));
        var undo = removed.undo().orElseThrow();
        assertEquals(ProjectDocuments.SaveStatus.SAVED, deletion.undo(undo, () -> false).status());
        assertEquals("changed", Files.readString(path));
        assertEquals(ProjectDocuments.SaveStatus.STALE, deletion.undo(undo, () -> false).status());
    }
}
