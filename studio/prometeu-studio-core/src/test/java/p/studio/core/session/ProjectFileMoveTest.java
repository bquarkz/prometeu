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

class ProjectFileMoveTest {
    @TempDir Path temp;

    @Test
    void moveRevalidatesAndUndoMovesOnlyTheSameFile() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var source = Files.writeString(root.resolve("source.pbs"), "source");
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var session = new DefaultDocumentSession(Map.of(), new TransactionalDraftStore(store));
        var moves = new ProjectFileMove(session, store, new ProjectSourceFileReader(root));
        var request = new ProjectSourceReader.FileEntry("source.pbs");
        var stale =
                (ProjectDocuments.MovePreview) moves.prepare(request, "target.pbs", () -> false);
        Files.writeString(source, "changed");
        assertEquals(ProjectDocuments.SaveStatus.CONFLICT, moves.move(stale, () -> false).status());
        var preview =
                (ProjectDocuments.MovePreview) moves.prepare(request, "target.pbs", () -> false);
        var moved = moves.move(preview, () -> false);
        assertEquals(ProjectDocuments.SaveStatus.SAVED, moved.status());
        assertFalse(Files.exists(source));
        assertEquals("changed", Files.readString(root.resolve("target.pbs")));
        assertEquals(
                ProjectDocuments.SaveStatus.SAVED,
                moves.undo(moved.undo().orElseThrow(), () -> false).status());
        assertEquals("changed", Files.readString(source));
        assertFalse(Files.exists(root.resolve("target.pbs")));
    }
}
