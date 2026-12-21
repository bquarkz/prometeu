package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ResourceEditContext;
import p.studio.core.project.ProjectSourceFileReader;

final class ProjectResourceTransactionsTest {
    @TempDir Path temporary;

    @Test
    void publishesClosedAndDirtyOpenSourcesAsOneResourceTransaction() throws Exception {
        runTransaction(false, false);
    }

    @Test
    void changedDiskPreventsCallbackAndLeavesOpenDraftIntact() throws Exception {
        runTransaction(true, false);
    }

    @Test
    void failedPublicationDoesNotChangeOpenDraft() throws Exception {
        runTransaction(false, true);
    }

    private void runTransaction(boolean changeDisk, boolean failPublication) throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var storage =
                Files.createDirectory(
                        temporary.toRealPath().resolve("private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        var openPath = root.resolve("open.pbs");
        var closedPath = root.resolve("closed.pbs");
        Files.writeString(openPath, "asset\n");
        Files.writeString(closedPath, "asset\n");
        try (var owned = ProjectDocumentSessionFactory.open(root, storage, "pbs", Map.of(), null)) {
            var local = new ProjectSourceFileReader(root);
            ProjectSourceReader reader =
                    (request, cancelled) ->
                            request instanceof ProjectSourceReader.FileEntry file
                                    ? local.read(file.relativePath(), "pbs", cancelled)
                                    : new ProjectSourceReader.Problem(
                                            ProjectSourceReader.Issue.NOT_ADMITTED);
            var adapter = owned.adapter(() -> () -> {}, null, reader);
            var request = new ProjectSourceReader.FileEntry("open.pbs");
            var observed = (ProjectSourceReader.Snapshot) reader.read(request, () -> false);
            var prepared =
                    (ProjectDocuments.Prepared) adapter.prepare(request, observed, () -> false);
            var editor = adapter.open(prepared);
            editor.replace(editor.snapshot().revision(), 5, 5, " draft");
            var before = editor.snapshot();
            var replacement = new ProjectDocuments.WorkspaceTextEdit(0, 5, "renamed");
            var edit =
                    new ProjectDocuments.WorkspaceEdit(
                            List.of(before),
                            List.of(
                                    new ProjectDocuments.WorkspaceFileEdit(
                                            "open.pbs", "asset draft\n", List.of(replacement)),
                                    new ProjectDocuments.WorkspaceFileEdit(
                                            "closed.pbs", "asset\n", List.of(replacement))),
                            List.of(
                                    new ProjectDocuments.WorkspaceFileEdit(
                                            "open.pbs", "asset\n", List.of(replacement)),
                                    new ProjectDocuments.WorkspaceFileEdit(
                                            "closed.pbs", "asset\n", List.of(replacement))),
                            ignored -> true);
            var transactions =
                    new ProjectResourceTransactions(
                            adapter,
                            owned.documents(),
                            owned.recovery(),
                            local,
                            () -> reader,
                            () -> 1L);
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.WorkspaceEditPreview.class,
                            transactions.prepare(edit, () -> false));
            if (changeDisk) Files.writeString(closedPath, "external\n");
            var calls = new AtomicInteger();
            var result =
                    transactions.publish(
                            preview,
                            new ResourceEditContext("asset rename", List.of("assets/item")),
                            () -> false,
                            () -> {
                                calls.incrementAndGet();
                                if (failPublication)
                                    throw new IllegalStateException("injected failure");
                                try {
                                    Files.writeString(openPath, "renamed\n");
                                    Files.writeString(closedPath, "renamed\n");
                                } catch (IOException error) {
                                    throw new UncheckedIOException(error);
                                }
                            });
            if (changeDisk) {
                assertEquals(ProjectDocuments.WorkspaceEditStatus.STALE, result.status());
                assertEquals(0, calls.get());
                assertEquals(before.text(), editor.snapshot().text());
            } else if (failPublication) {
                assertEquals(ProjectDocuments.WorkspaceEditStatus.UNCERTAIN, result.status());
                assertEquals(1, calls.get());
                assertEquals(before.text(), editor.snapshot().text());
            } else {
                assertEquals(ProjectDocuments.WorkspaceEditStatus.APPLIED, result.status());
                assertEquals(1, calls.get());
                assertEquals("renamed draft\n", editor.snapshot().text());
                assertTrue(editor.snapshot().dirty());
                assertEquals("renamed\n", Files.readString(openPath));
                assertEquals("renamed\n", Files.readString(closedPath));
                assertEquals(
                        ProjectDocuments.SaveStatus.SAVED,
                        editor.save(editor.snapshot().revision(), () -> false).status());
                assertEquals("renamed draft\n", Files.readString(openPath));
            }
        }
    }
}
