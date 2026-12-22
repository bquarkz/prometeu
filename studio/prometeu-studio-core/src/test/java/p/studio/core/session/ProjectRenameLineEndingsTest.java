package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;

class ProjectRenameLineEndingsTest {
    @TempDir Path temp;

    @Test
    void renamePreservesDiskUntilApprovedLineEndingConversion() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var storage =
                Files.createDirectory(
                        temp.toRealPath().resolve("private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        var path = root.resolve("closed.pbs");
        Files.writeString(path, "\ufeffasset\r\nline\r\n");
        try (var owned = ProjectDocumentSessionFactory.open(root, storage, "pbs", Map.of(), null)) {
            var local = new ProjectSourceFileReader(root);
            ProjectSourceReader reader =
                    (request, cancelled) ->
                            local.read(
                                    ((ProjectSourceReader.FileEntry) request).relativePath(),
                                    "pbs",
                                    cancelled);
            var adapter = owned.adapter(() -> () -> {}, null, reader);
            var transactions =
                    new ProjectResourceTransactions(
                            adapter,
                            owned.documents(),
                            owned.recovery(),
                            local,
                            () -> reader,
                            () -> 1L);
            var file =
                    new ProjectDocuments.WorkspaceFileEdit(
                            "closed.pbs",
                            "asset\nline\n",
                            List.of(new ProjectDocuments.WorkspaceTextEdit(0, 5, "renamed")));
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.WorkspaceEditPreview.class,
                            transactions.prepare(
                                    new ProjectDocuments.WorkspaceEdit(
                                            List.of(),
                                            List.of(file),
                                            List.of(file),
                                            ignored -> true),
                                    () -> false));
            var result = transactions.publishRename(preview, () -> false);
            assertTrue(result.result().success());
            var editor = result.result().files().getFirst().editor();
            assertEquals("\ufeffasset\r\nline\r\n", Files.readString(path));
            assertEquals("renamed\nline\n", editor.snapshot().text());
            assertTrue(editor.save(editor.snapshot().revision(), true, () -> false).success());
            assertEquals("\ufeffrenamed\nline\n", Files.readString(path));
            var undo =
                    adapter.replaySemanticRename(
                            result.command(), result.command(), false, () -> false);
            assertTrue(undo.result().success());
            assertEquals("asset\nline\n", editor.snapshot().text());
            assertEquals("\ufeffrenamed\nline\n", Files.readString(path));
            assertTrue(editor.save(editor.snapshot().revision(), true, () -> false).success());
            assertEquals("\ufeffasset\nline\n", Files.readString(path));
        }
    }
}
