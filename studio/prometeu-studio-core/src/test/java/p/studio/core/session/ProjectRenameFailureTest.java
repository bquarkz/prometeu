package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

class ProjectRenameFailureTest {
    @TempDir Path temp;

    @Test
    void cancellationBeforePublicationLeavesDocumentUntouched() throws Exception {
        exerciseCancellation(1);
        exerciseCancellation(2);
    }

    private void exerciseCancellation(int trigger) throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("cancel-project-" + trigger));
        var storage =
                Files.createDirectory(
                        temp.toRealPath().resolve("cancel-private-" + trigger),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        Files.writeString(root.resolve("open.pbs"), "before");
        try (var owned = ProjectDocumentSessionFactory.open(root, storage, "pbs", Map.of(), null)) {
            var files = new ProjectSourceFileReader(root);
            ProjectSourceReader reader =
                    (request, cancelled) ->
                            files.read(
                                    ((ProjectSourceReader.FileEntry) request).relativePath(),
                                    "pbs",
                                    cancelled);
            var adapter = owned.adapter(() -> () -> {}, null, reader);
            var request = new ProjectSourceReader.FileEntry("open.pbs");
            var editor =
                    adapter.open(
                            (ProjectDocuments.Prepared)
                                    adapter.prepare(
                                            request,
                                            (ProjectSourceReader.Snapshot)
                                                    reader.read(request, () -> false),
                                            () -> false));
            var edit =
                    new ProjectDocuments.WorkspaceFileEdit(
                            "open.pbs",
                            "before",
                            List.of(new ProjectDocuments.WorkspaceTextEdit(0, 6, "after")));
            var calls = new AtomicInteger();
            var cancelled = new AtomicBoolean();
            ProjectDocuments.WorkspaceEditValidation validation =
                    ignored -> {
                        if (calls.incrementAndGet() == trigger) {
                            cancelled.set(true);
                            return false;
                        }
                        return true;
                    };
            var transactions =
                    new ProjectResourceTransactions(
                            adapter,
                            owned.documents(),
                            owned.recovery(),
                            files,
                            () -> reader,
                            () -> 1L);
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.WorkspaceEditPreview.class,
                            transactions.prepare(
                                    new ProjectDocuments.WorkspaceEdit(
                                            List.of(editor.snapshot()), List.of(edit), validation),
                                    () -> false));
            var result = transactions.publishRename(preview, cancelled::get);
            assertEquals(ProjectDocuments.WorkspaceEditStatus.STALE, result.result().status());
            assertTrue(owned.recovery().fileIntents().isEmpty());
            assertEquals("before", editor.snapshot().text());
            assertEquals("before", Files.readString(root.resolve("open.pbs")));
            assertTrue(
                    editor.replace(editor.snapshot().revision(), 0, 1, "z").text().startsWith("z"));
        }
    }
}
