package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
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

    @Test
    void appliesReviewedCorrectionOnlyToTheCurrentAuthorizedBuffer() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("quick-fix-project"));
        var storage =
                Files.createDirectory(
                        temporary.toRealPath().resolve("quick-fix-private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        var path = root.resolve("main.pbs");
        Files.writeString(path, "value\n");
        Files.writeString(root.resolve("other.pbs"), "other\n");
        try (var owned = ProjectDocumentSessionFactory.open(root, storage, "pbs", Map.of(), null)) {
            var local = new ProjectSourceFileReader(root);
            ProjectSourceReader reader =
                    (request, cancelled) ->
                            local.read(
                                    ((ProjectSourceReader.FileEntry) request).relativePath(),
                                    "pbs",
                                    cancelled);
            var adapter = owned.adapter(() -> () -> {}, null, reader);
            assertTrue(adapter.supportsWorkspaceEdits());
            var control = new AtomicInteger(1);
            adapter.configureControlGeneration(control::get);
            var request = new ProjectSourceReader.FileEntry("main.pbs");
            var snapshot = (ProjectSourceReader.Snapshot) reader.read(request, () -> false);
            var editor =
                    adapter.open(
                            assertInstanceOf(
                                    ProjectDocuments.Prepared.class,
                                    adapter.prepare(request, snapshot, () -> false)));
            editor.replace(editor.snapshot().revision(), 5, 5, " draft");
            var otherRequest = new ProjectSourceReader.FileEntry("other.pbs");
            var other =
                    adapter.open(
                            assertInstanceOf(
                                    ProjectDocuments.Prepared.class,
                                    adapter.prepare(
                                            otherRequest,
                                            (ProjectSourceReader.Snapshot)
                                                    reader.read(otherRequest, () -> false),
                                            () -> false)));
            other.replace(other.snapshot().revision(), 5, 5, " draft");
            var otherBefore = other.snapshot();
            var validDiagnostic = new AtomicBoolean(true);
            var correction = new ProjectDocuments.WorkspaceTextEdit(0, 5, "corrected");
            Supplier<ProjectDocuments.WorkspaceEditPreview> prepare =
                    () -> {
                        var target = editor.snapshot();
                        var edit =
                                new ProjectDocuments.WorkspaceFileEdit(
                                        target.path(), target.text(), List.of(correction));
                        return assertInstanceOf(
                                ProjectDocuments.WorkspaceEditPreview.class,
                                adapter.prepareSingleDocumentWorkspaceEdit(
                                        target,
                                        edit,
                                        ignored -> validDiagnostic.get(),
                                        () -> false));
                    };
            var before = editor.snapshot();
            var expiredDiagnostic = prepare.get();
            validDiagnostic.set(false);
            assertEquals(
                    ProjectDocuments.WorkspaceEditStatus.STALE,
                    adapter.applyWorkspaceEdit(expiredDiagnostic, () -> false).status());
            validDiagnostic.set(true);
            var expiredAuthority = prepare.get();
            control.incrementAndGet();
            assertEquals(
                    ProjectDocuments.WorkspaceEditStatus.STALE,
                    adapter.applyWorkspaceEdit(expiredAuthority, () -> false).status());
            assertEquals(
                    ProjectDocuments.WorkspaceEditStatus.CANCELLED,
                    adapter.applyWorkspaceEdit(prepare.get(), () -> true).status());
            assertEquals(before, editor.snapshot());

            var expiredRevision = prepare.get();
            editor.replace(before.revision(), 11, 11, " edit");
            var updated = editor.snapshot();
            assertEquals(
                    ProjectDocuments.WorkspaceEditStatus.STALE,
                    adapter.applyWorkspaceEdit(expiredRevision, () -> false).status());
            assertEquals(updated, editor.snapshot());
            assertInstanceOf(
                    ProjectDocuments.WorkspaceEditProblem.class,
                    adapter.prepareSingleDocumentWorkspaceEdit(
                            before,
                            new ProjectDocuments.WorkspaceFileEdit(
                                    before.path(), before.text(), List.of(correction)),
                            ignored -> true,
                            () -> false));
            var current = prepare.get();
            var result = adapter.applyWorkspaceEdit(current, () -> false);
            assertEquals(ProjectDocuments.WorkspaceEditStatus.APPLIED, result.status());
            var applied = result.files().getFirst();
            assertSame(editor, applied.editor());
            assertEquals(updated, applied.before());
            assertEquals("corrected draft edit\n", applied.after().text());
            assertEquals(applied.after(), editor.snapshot());
            assertEquals(otherBefore, other.snapshot());
            assertEquals("value\n", Files.readString(path));
            assertTrue(owned.recovery().fileIntents().isEmpty());
            assertEquals(
                    ProjectDocuments.WorkspaceEditStatus.STALE,
                    adapter.applyWorkspaceEdit(current, () -> false).status());
        }
    }

    @Test
    void largeRenameOpensDocumentWithoutWritingDisk() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("large-project"));
        var storage =
                Files.createDirectory(
                        temporary.toRealPath().resolve("large-private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        var path = root.resolve("closed.pbs");
        var text = "a".repeat(600 * 1024);
        Files.writeString(path, text);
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
                            text,
                            List.of(new ProjectDocuments.WorkspaceTextEdit(0, 1, "b")));
            var edit =
                    new ProjectDocuments.WorkspaceEdit(
                            adapter.languageDocuments(), List.of(file), List.of(), ignored -> true);
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.WorkspaceEditPreview.class,
                            transactions.prepare(edit, () -> false));
            var result = transactions.publishRename(preview, () -> false);
            assertEquals(ProjectDocuments.WorkspaceEditStatus.APPLIED, result.result().status());
            assertEquals(text, Files.readString(path));
            assertEquals(
                    "b" + text.substring(1), result.result().files().getFirst().after().text());
            assertTrue(result.result().files().getFirst().after().dirty());
            assertTrue(owned.recovery().fileIntents().isEmpty());
        }
    }

    @Test
    void renameCapturesPostPublicationBaselineBeforeExternalChange() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("rename-project"));
        var storage =
                Files.createDirectory(
                        temporary.toRealPath().resolve("rename-private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        var path = root.resolve("closed.pbs");
        Files.writeString(path, "asset\n");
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
                            "asset\n",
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
            var released = new CountDownLatch(1);
            var changed = new CountDownLatch(1);
            var executor = Executors.newSingleThreadExecutor();
            try {
                var future =
                        executor.submit(() -> {
                            var publication = transactions.publishRename(preview, () -> false);
                            released.countDown();
                            changed.await();
                            return publication;
                        });
                assertTrue(released.await(10, TimeUnit.SECONDS));
                Files.writeString(path, "external\n");
                changed.countDown();
                var publication = future.get(10, TimeUnit.SECONDS);
                assertEquals(
                        ProjectDocuments.WorkspaceEditStatus.APPLIED,
                        publication.result().status());
                assertEquals(
                        "asset\n",
                        publication.command().entries().get(0).afterFile().snapshot().text());
                assertEquals(
                        "asset\n",
                        publication.command().entries().get(0).beforeFile().snapshot().text());
            } finally {
                changed.countDown();
                executor.shutdownNow();
            }
        }
    }

    @Test
    void replayRestoresClosedFileAndRejectsExternalChanges() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("replay-project"));
        var storage =
                Files.createDirectory(
                        temporary.toRealPath().resolve("replay-private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        var path = root.resolve("closed.pbs");
        Files.writeString(path, "asset\n");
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
                            "asset\n",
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
            var initial = transactions.publishRename(preview, () -> false);
            assertTrue(initial.result().success());
            var undo =
                    adapter.replaySemanticRename(
                            initial.command(), initial.command(), false, () -> false);
            assertTrue(undo.result().success());
            assertEquals("asset\n", Files.readString(path));
            var redo =
                    adapter.replaySemanticRename(
                            initial.command(), undo.command(), true, () -> false);
            assertTrue(redo.result().success());
            assertEquals("asset\n", Files.readString(path));
            assertEquals("renamed\n", redo.result().files().getFirst().after().text());
            Files.writeString(path, "external\n");
            var stale =
                    adapter.replaySemanticRename(
                            initial.command(), redo.command(), false, () -> false);
            assertEquals(ProjectDocuments.WorkspaceEditStatus.STALE, stale.result().status());
            assertEquals("external\n", Files.readString(path));
        }
    }

    @Test
    void replayRestoresDirtyOpenAndClosedSourcesTogether() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("mixed-project"));
        var storage =
                Files.createDirectory(
                        temporary.toRealPath().resolve("mixed-private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        Files.writeString(root.resolve("open.pbs"), "asset\n");
        Files.writeString(root.resolve("closed.pbs"), "asset\n");
        Files.writeString(root.resolve("unaffected.pbs"), "untouched\n");
        try (var owned = ProjectDocumentSessionFactory.open(root, storage, "pbs", Map.of(), null)) {
            var local = new ProjectSourceFileReader(root);
            ProjectSourceReader reader =
                    (request, cancelled) ->
                            local.read(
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
            editor.replace(editor.snapshot().revision(), 5, 5, " draft");
            var otherRequest = new ProjectSourceReader.FileEntry("unaffected.pbs");
            var other =
                    adapter.open(
                            (ProjectDocuments.Prepared)
                                    adapter.prepare(
                                            otherRequest,
                                            (ProjectSourceReader.Snapshot)
                                                    reader.read(otherRequest, () -> false),
                                            () -> false));
            var before = editor.snapshot();
            var change = new ProjectDocuments.WorkspaceTextEdit(0, 5, "renamed");
            var files =
                    List.of(
                            new ProjectDocuments.WorkspaceFileEdit(
                                    "open.pbs", before.text(), List.of(change)),
                            new ProjectDocuments.WorkspaceFileEdit(
                                    "closed.pbs", "asset\n", List.of(change)));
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
                            transactions.prepare(
                                    new ProjectDocuments.WorkspaceEdit(
                                            List.of(before, other.snapshot()),
                                            files,
                                            ignored -> true),
                                    () -> false));
            var initial = transactions.publishRename(preview, () -> false);
            assertTrue(initial.result().success());
            assertEquals("renamed draft\n", editor.snapshot().text());
            var undo =
                    adapter.replaySemanticRename(
                            initial.command(), initial.command(), false, () -> false);
            assertTrue(undo.result().success());
            assertEquals("asset draft\n", editor.snapshot().text());
            assertTrue(editor.snapshot().dirty());
            assertEquals("asset\n", Files.readString(root.resolve("closed.pbs")));
            var redo =
                    adapter.replaySemanticRename(
                            initial.command(), undo.command(), true, () -> false);
            assertTrue(redo.result().success());
            assertEquals("renamed draft\n", editor.snapshot().text());
            assertEquals("asset\n", Files.readString(root.resolve("closed.pbs")));
            assertEquals(
                    "renamed\n",
                    initial.result().files().stream()
                            .filter(file -> file.before().path().equals("closed.pbs"))
                            .findFirst()
                            .orElseThrow()
                            .editor()
                            .snapshot()
                            .text());
            var closedEditor =
                    initial.result().files().stream()
                            .filter(file -> file.before().path().equals("closed.pbs"))
                            .findFirst()
                            .orElseThrow()
                            .editor();
            assertTrue(
                    closedEditor.save(closedEditor.snapshot().revision(), () -> false).success());
            assertEquals("renamed\n", Files.readString(root.resolve("closed.pbs")));
            var undoAfterSave =
                    adapter.replaySemanticRename(
                            initial.command(), redo.command(), false, () -> false);
            assertTrue(undoAfterSave.result().success());
            assertEquals("asset\n", closedEditor.snapshot().text());
            assertTrue(closedEditor.snapshot().dirty());
        }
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
