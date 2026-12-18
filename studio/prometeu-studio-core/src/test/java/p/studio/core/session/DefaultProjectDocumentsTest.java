package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.AutomationConnectionLifecycle;
import p.studio.api.automation.ControlDeniedException;
import p.studio.api.automation.ControlResult;
import p.studio.api.automation.DocumentHandoff;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectSourceReader.FileEntry;
import p.studio.api.project.ProjectSourceReader.Origin;
import p.studio.api.project.ProjectSourceReader.Snapshot;
import p.studio.api.project.ProjectSourceReader.SolutionSource;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectDocuments.Editor;
import p.studio.api.session.ProjectDocuments.FileEffect;
import p.studio.api.session.ProjectDocuments.SaveStatus;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.core.project.RecoverySourceFaults;
import p.studio.core.support.ControlledOperations;

final class DefaultProjectDocumentsTest {
    @TempDir Path temporary;
    private static final FileEntry FILE = new FileEntry("src/main.pbs");
    private static final SolutionSource SOLUTION = new SolutionSource("source:main");
    private Path root;
    private ProjectSourceReader reader;

    @BeforeEach
    void setUp() throws Exception {
        root = Files.createDirectory(temporary.resolve("project")).toRealPath();
        try (var filesystemRoot = Files.newDirectoryStream(root.getRoot())) {
            assumeTrue(filesystemRoot instanceof SecureDirectoryStream<?>);
        }
        assumeTrue(root.getFileSystem().supportedFileAttributeViews().contains("unix"));
        assumeTrue(
                "Mac OS X".equals(System.getProperty("os.name")),
                "Current native editing capability");
        Files.createDirectory(root.resolve("src"));
        final var local = new ProjectSourceFileReader(root);
        reader =
                (request, cancelled) ->
                        switch (request) {
                            case FileEntry file ->
                                    local.read(file.relativePath(), "pbs", cancelled);
                            case SolutionSource solution -> {
                                assertEquals(SOLUTION, solution);
                                yield local.readAdmitted(
                                        root.resolve(FILE.relativePath()), "pbs", cancelled);
                            }
                            case ProjectSourceReader.InstalledSource installed ->
                                    new ProjectSourceReader.Problem(
                                            ProjectSourceReader.Issue.NOT_ADMITTED);
                        };
    }

    @Test
    void aliasesConvergeAndSavePreservesBomDelimitersPermissionsAndIntentionalFinalTerminator()
            throws Exception {
        final var fixture = fixture(reader);
        final var documents = fixture.documents();
        int counter = 0;
        for (final var separator : List.of("\n", "\r\n", "\r")) {
            for (final var bom : List.of("", "\ufeff")) {
                final var selector = new FileEntry("src/format-" + counter++ + ".pbs");
                final var path =
                        Files.writeString(
                                root.resolve(selector.relativePath()),
                                bom + "😀 one" + separator + "last" + separator);
                final var permissions = PosixFilePermissions.fromString("rwxr-----");
                Files.setPosixFilePermissions(path, permissions);
                final var editor = open(documents, reader, selector);
                final var first = editor.snapshot();
                assertEquals("😀 one\nlast\n", first.text());
                assertFalse(first.dirty());
                final int start = first.text().indexOf("one");
                final var draft = editor.replace(first.revision(), start, start + 3, "two");
                assertTrue(draft.dirty());
                assertEquals(
                        bom + "😀 one" + separator + "last" + separator, Files.readString(path));

                // The native undo manager supplies the inverse range through the same port.
                final var undone = editor.replace(draft.revision(), start, start + 3, "one");
                assertFalse(undone.dirty());
                final var edited = editor.replace(undone.revision(), start, start + 3, "two");
                final var noTerminator =
                        editor.replace(
                                edited.revision(),
                                edited.text().length() - 1,
                                edited.text().length(),
                                "");
                assertFalse(editor.close(edited.revision(), true));
                assertFalse(editor.close(noTerminator.revision(), false));

                final var save = editor.save(noTerminator.revision(), () -> false);
                assertEquals(SaveStatus.SAVED, save.status(), save::message);
                final var receipt = save.receipt().orElseThrow();
                assertEquals(noTerminator.binding(), receipt.binding());
                assertEquals(noTerminator.id(), receipt.id());
                assertEquals(noTerminator.path(), receipt.path());
                assertEquals(noTerminator.revision(), receipt.revision());
                assertEquals(bom + "😀 two" + separator + "last", Files.readString(path));
                assertEquals(permissions, Files.getPosixFilePermissions(path));
                assertEquals(read(reader, selector).format().sha256(), receipt.sha256());
                assertFalse(editor.snapshot().dirty());

                final var restored =
                        editor.replace(
                                noTerminator.revision(),
                                noTerminator.text().length(),
                                noTerminator.text().length(),
                                "\n");
                final var second = editor.save(restored.revision(), () -> false);
                assertEquals(SaveStatus.SAVED, second.status(), second::message);
                assertEquals(
                        bom + "😀 two" + separator + "last" + separator, Files.readString(path));
                assertTrue(editor.close(restored.revision(), false));
            }
        }

        Files.writeString(root.resolve(FILE.relativePath()), "alias");
        final var files = open(documents, reader, FILE);
        final var solution = open(documents, reader, SOLUTION);
        assertSame(files, solution);
        assertEquals(1, documents.languageDocuments().size());
        assertFalse(
                DocumentHandoff.class.isInstance(documents),
                "The public port must not expose privileged saves");
    }

    @Test
    void rejectsMixedManagedInstalledAndHardLinkedFilesAndMalformedDraftBytes() throws Exception {
        final var documents = fixture(reader).documents();
        Files.writeString(root.resolve(FILE.relativePath()), "a\r\nb\rc");
        final var mixed =
                assertInstanceOf(
                        ProjectDocuments.Problem.class,
                        documents.prepare(FILE, read(reader, FILE), () -> false));
        assertTrue(mixed.message().contains("Mixed"));

        final var protectedFile = new FileEntry("Prometeu.json");
        Files.writeString(root.resolve(protectedFile.relativePath()), "{}");
        final var protectedSnapshot = read(reader, protectedFile);
        assertEquals(Origin.STUDIO_MANAGED, protectedSnapshot.origin());
        final var forged =
                new Snapshot(
                        protectedSnapshot.id(),
                        protectedSnapshot.path(),
                        Origin.PROJECT,
                        protectedSnapshot.languageId(),
                        protectedSnapshot.text(),
                        protectedSnapshot.format());
        assertInstanceOf(
                ProjectDocuments.Problem.class,
                documents.prepare(protectedFile, forged, () -> false));
        final var protectedFolder = new FileEntry("Assets/index.json");
        Files.createDirectory(root.resolve("Assets"));
        Files.writeString(root.resolve(protectedFolder.relativePath()), "{}");
        assertEquals(Origin.STUDIO_MANAGED, read(reader, protectedFolder).origin());

        for (final var origin : List.of(Origin.SDK, Origin.CORE)) {
            final var installed = new ProjectSourceReader.InstalledSource(origin.name());
            final var snapshot =
                    new Snapshot(
                            origin.name(),
                            protectedSnapshot.path(),
                            origin,
                            protectedSnapshot.languageId(),
                            protectedSnapshot.text(),
                            protectedSnapshot.format());
            assertInstanceOf(
                    ProjectDocuments.Problem.class,
                    documents.prepare(installed, snapshot, () -> false));
        }

        final var target = Files.writeString(root.resolve(FILE.relativePath()), "single");
        final var alias = Files.createLink(root.resolve("alias.pbs"), target);
        assertInstanceOf(
                ProjectDocuments.Problem.class,
                documents.prepare(FILE, read(reader, FILE), () -> false));
        Files.delete(alias);
        final var editor = open(documents, reader, FILE);
        final var current = editor.snapshot();
        final var malformed =
                editor.replace(current.revision(), 0, 0, String.valueOf((char) 0xd800));
        assertEquals(
                SaveStatus.UNSUPPORTED, editor.save(malformed.revision(), () -> false).status());
        assertTrue(editor.snapshot().dirty());
        assertEquals("single", Files.readString(target));
        final var repaired = editor.replace(malformed.revision(), 0, 1, "😀");
        assertEquals(SaveStatus.SAVED, editor.save(repaired.revision(), () -> false).status());
        assertEquals("😀single", Files.readString(target));
    }

    @Test
    void externalBytesSameByteReplacementAndMovedParentCannotBeOverwritten() throws Exception {
        final var target = Files.writeString(root.resolve(FILE.relativePath()), "baseline");
        final var documents = fixture(reader).documents();
        final var editor = open(documents, reader, FILE);
        final var draft = editor.replace(editor.snapshot().revision(), 0, 8, "draft");

        Files.writeString(target, "new disk");
        assertEquals(SaveStatus.CONFLICT, editor.save(draft.revision(), () -> false).status());
        assertEquals("new disk", Files.readString(target));

        Files.writeString(target, "baseline");
        final var originalKey = Files.readAttributes(target, BasicFileAttributes.class).fileKey();
        Files.move(target, target.resolveSibling("original"));
        Files.writeString(target, "baseline");
        assertEquals(SaveStatus.CONFLICT, editor.save(draft.revision(), () -> false).status());
        assertEquals("baseline", Files.readString(target));

        Files.delete(target);
        final var oldParent = Files.move(target.getParent(), root.resolve("old-src"));
        Files.createDirectory(target.getParent());
        Files.move(oldParent.resolve("original"), target);
        assertEquals(
                originalKey, Files.readAttributes(target, BasicFileAttributes.class).fileKey());
        assertEquals("baseline", Files.readString(target));
        assertEquals(SaveStatus.CONFLICT, editor.save(draft.revision(), () -> false).status());
        assertEquals("baseline", Files.readString(target));
        assertEquals("draft", editor.snapshot().text());
        assertTrue(editor.snapshot().dirty());
        assertTrue(editor.close(draft.revision(), true));
    }

    @Test
    void firstSaveBindsTheDraftInPlaceAndKeepsLaterEditsDirty() throws Exception {
        final var gate = new ReadGate(reader);
        final var documents = fixture(gate.reader()).documents();
        final var editor = documents.createDraft();
        final var empty = editor.snapshot();
        assertFalse(empty.bound());
        assertNull(empty.sourceId());
        assertEquals(List.of(empty), documents.languageDocuments());
        assertEquals(
                SaveStatus.DESTINATION_REQUIRED,
                editor.save(empty.revision(), () -> false).status());
        final var first = editor.replace(empty.revision(), 0, 0, "😀 first\n");
        final var target = root.resolve(FILE.relativePath());
        gate.arm.set(true);
        try (var worker = Executors.newSingleThreadExecutor()) {
            final var pending =
                    worker.submit(() ->
                            editor.saveAs(first.revision(), FILE.relativePath(), () -> false));
            try {
                assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
                assertEquals(first.text(), Files.readString(target));
                assertFalse(editor.snapshot().bound());
                assertThrows(IllegalStateException.class, () -> open(documents, reader, FILE));
                final var competing = documents.createDraft();
                final var competingDraft = competing.snapshot();
                assertEquals(
                        SaveStatus.CONFLICT,
                        competing
                                .saveAs(competingDraft.revision(), "src/MAIN.PBS", () -> false)
                                .status());
                assertEquals(competingDraft, competing.snapshot());
                assertTrue(competing.close(competingDraft.revision(), true));
                final var later = editor.replace(first.revision(), 3, 8, "second");
                gate.release.countDown();
                final var save = pending.get(5, TimeUnit.SECONDS);
                assertEquals(SaveStatus.SAVED, save.status(), save::message);
                final var receipt = save.receipt().orElseThrow();
                final var source = save.source().orElseThrow();
                final var bound = editor.snapshot();
                assertEquals(empty.id(), bound.id());
                assertNotEquals(empty.binding(), bound.binding());
                assertEquals(receipt.binding(), bound.binding());
                assertEquals(first.revision(), receipt.revision());
                assertEquals(source.format().sha256(), receipt.sha256());
                assertEquals(source.id(), bound.sourceId());
                assertEquals(first.text(), source.text());
                assertEquals(later.revision(), bound.revision());
                assertEquals("😀 second\n", bound.text());
                assertTrue(bound.dirty());
                assertEquals(List.of(bound), documents.languageDocuments());
                assertSame(editor, open(documents, reader, FILE));
                assertSame(editor, open(documents, reader, SOLUTION));
                assertEquals(SaveStatus.SAVED, editor.save(bound.revision(), () -> false).status());
                assertEquals(bound.text(), Files.readString(target));
            } finally {
                gate.release.countDown();
            }
        }
    }

    @Test
    void unnamedDraftVetoesHandoffAndAnExplicitSaveCanCreateAnEmptyFile() throws Exception {
        final var target = Files.writeString(root.resolve(FILE.relativePath()), "on disk");
        final var fixture = fixture(reader);
        final var documents = fixture.documents();
        final var named = open(documents, reader, FILE);
        named.replace(named.snapshot().revision(), 0, 7, "manual");
        final var unnamed = documents.createDraft();
        final var empty = unnamed.snapshot();

        assertEquals(
                ControlResult.Status.DIRTY_DOCUMENTS,
                fixture.automation()
                        .beginIntegratedActivity()
                        .toCompletableFuture()
                        .join()
                        .status());
        final var grant = fixture.automation().grant(true).toCompletableFuture();
        fixture.operations().last.finish();
        assertEquals(ControlResult.Status.SAVE_FAILED, grant.get(5, TimeUnit.SECONDS).status());
        assertEquals("on disk", Files.readString(target));
        assertTrue(named.snapshot().dirty());
        assertEquals(empty, unnamed.snapshot());

        final var save = unnamed.saveAs(empty.revision(), "src/empty.pbs", () -> false);
        assertEquals(SaveStatus.SAVED, save.status(), save::message);
        assertEquals(0, Files.size(root.resolve("src/empty.pbs")));
        assertEquals(empty.revision(), unnamed.snapshot().revision());
        assertFalse(unnamed.snapshot().dirty());
    }

    @Test
    void firstSaveRejectsAliasesOfLiveBindingsEvenWhenTheBackingFileWasRemoved() throws Exception {
        final var target = Files.writeString(root.resolve("src/\u00e9dit.PBS"), "one editor");
        final var documents = fixture(reader).documents();
        final var existing = open(documents, reader, new FileEntry("src/\u00e9dit.PBS"));
        Files.delete(target);
        final var draft = documents.createDraft();
        final var before = draft.snapshot();
        final var collision = draft.saveAs(before.revision(), "src/e\u0301dit.pbs", () -> false);
        assertEquals(SaveStatus.CONFLICT, collision.status());
        assertEquals(before, draft.snapshot());
        assertTrue(existing.snapshot().available());
        try (var entries = Files.list(target.getParent())) {
            assertEquals(List.of(), entries.toList());
        }
    }

    @Test
    void retryOfUncertainFirstSaveReconcilesItsOriginalDestinationAndRevision() throws Exception {
        final var admit = new AtomicBoolean(false);
        final ProjectSourceReader unreliable =
                (request, cancelled) ->
                        admit.get()
                                ? reader.read(request, cancelled)
                                : new ProjectSourceReader.Problem(
                                        ProjectSourceReader.Issue.UNAVAILABLE);
        final var documents = fixture(unreliable).documents();
        final var editor = documents.createDraft();
        final var target = root.resolve(FILE.relativePath());
        final var first = editor.replace(editor.snapshot().revision(), 0, 0, "published");
        final var uncertain = editor.saveAs(first.revision(), FILE.relativePath(), () -> false);
        assertEquals(SaveStatus.UNCERTAIN, uncertain.status(), uncertain::message);
        assertFalse(editor.snapshot().bound());
        assertEquals(FILE.relativePath(), editor.pendingDestination().orElseThrow());
        final var key = Files.readAttributes(target, BasicFileAttributes.class).fileKey();
        final var later = editor.replace(first.revision(), 9, 9, " then edited");
        final var different = editor.saveAs(later.revision(), "src/different.pbs", () -> false);
        assertEquals(SaveStatus.UNCERTAIN, different.status());
        assertFalse(Files.exists(root.resolve("src/different.pbs")));
        admit.set(true);
        final var reconciled = editor.save(later.revision(), () -> false);
        assertEquals(SaveStatus.SAVED, reconciled.status(), reconciled::message);
        assertEquals(first.revision(), reconciled.receipt().orElseThrow().revision());
        assertEquals(key, Files.readAttributes(target, BasicFileAttributes.class).fileKey());
        assertEquals(first.text(), Files.readString(target));
        assertEquals(later.text(), editor.snapshot().text());
        assertTrue(editor.snapshot().dirty());
        assertTrue(editor.pendingDestination().isEmpty());
    }

    @Test
    void saveReceiptForRLeavesRPlusOneDirtyAndSecondSaveUsesNewPublishedIdentity()
            throws Exception {
        final var target = Files.writeString(root.resolve(FILE.relativePath()), "old");
        final var gate = new ReadGate(reader);
        final var fixture = fixture(gate.reader());
        final var editor = open(fixture.documents(), reader, FILE);
        final var r = editor.replace(editor.snapshot().revision(), 0, 3, "first");
        gate.arm.set(true);
        try (var worker = Executors.newSingleThreadExecutor()) {
            final var pending = worker.submit(() -> editor.save(r.revision(), () -> false));
            try {
                assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
                final var later = editor.replace(r.revision(), 5, 5, " second");
                assertEquals(SaveStatus.BUSY, editor.save(later.revision(), () -> false).status());
                assertEquals(
                        ControlResult.Status.BUSY,
                        fixture.automation().grant(false).toCompletableFuture().join().status());
                gate.release.countDown();

                final var saved = pending.get(5, TimeUnit.SECONDS);
                assertEquals(SaveStatus.SAVED, saved.status(), saved::message);
                assertEquals(r.revision(), saved.receipt().orElseThrow().revision());
                assertEquals("first", Files.readString(target));
                assertEquals(later, editor.snapshot());
                assertTrue(editor.snapshot().dirty());
                final var settled = editor.save(later.revision(), () -> false);
                assertEquals(SaveStatus.SAVED, settled.status(), settled::message);
                assertEquals(later.revision(), settled.receipt().orElseThrow().revision());
                assertEquals("first second", Files.readString(target));
                assertFalse(editor.snapshot().dirty());
            } finally {
                gate.release.countDown();
            }
        }
    }

    @Test
    void closeWaitsForManualSaveWorkerAndLeavesItsCancelledDraftInMemory() throws Exception {
        final var target = Files.writeString(root.resolve(FILE.relativePath()), "old");
        final var gate = new ReadGate(reader);
        final var fixture = fixture(gate.reader());
        final var editor = open(fixture.documents(), reader, FILE);
        final var draft = editor.replace(editor.snapshot().revision(), 0, 3, "draft");
        gate.arm.set(true);
        try (var worker = Executors.newSingleThreadExecutor()) {
            final var saving = worker.submit(() -> editor.save(draft.revision(), () -> false));
            try {
                assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
                final var closing = fixture.automation().closeAsync().toCompletableFuture();
                assertFalse(closing.isDone());
                gate.release.countDown();
                assertEquals(SaveStatus.CANCELLED, saving.get(5, TimeUnit.SECONDS).status());
                assertTrue(closing.get(5, TimeUnit.SECONDS).success());
                assertTrue(editor.snapshot().dirty());
                assertEquals("old", Files.readString(target));
            } finally {
                gate.release.countDown();
            }
        }
    }

    @Test
    void explicitGrantSavesAuthoritativelyAndReclaimRefreshesOnlySettledDocuments()
            throws Exception {
        final var target = Files.writeString(root.resolve(FILE.relativePath()), "old");
        final var fixture = fixture(reader);
        final var automation = fixture.automation();
        final var editor = open(fixture.documents(), reader, FILE);
        final var draft = editor.replace(editor.snapshot().revision(), 0, 3, "manual");

        assertEquals(
                ControlResult.Status.DIRTY_DOCUMENTS,
                automation.beginIntegratedActivity().toCompletableFuture().join().status());
        assertEquals(
                ControlResult.Status.DIRTY_DOCUMENTS,
                automation.grant(false).toCompletableFuture().join().status());
        assertEquals("old", Files.readString(target));
        final var granting = automation.grant(true).toCompletableFuture();
        assertFalse(granting.isDone());
        assertThrows(
                ControlDeniedException.class, () -> editor.replace(draft.revision(), 0, 0, "!"));
        fixture.operations().last.finish();
        assertEquals(ControlResult.Status.GRANTED, granting.get(5, TimeUnit.SECONDS).status());
        assertEquals("manual", Files.readString(target));
        assertFalse(editor.snapshot().dirty());

        assertTrue(automation.acquire().success());
        Files.writeString(target, "agent");
        final var reclaiming = automation.reclaim().toCompletableFuture();
        assertFalse(reclaiming.isDone());
        fixture.operations().last.finish();
        assertTrue(reclaiming.get(5, TimeUnit.SECONDS).success());
        assertEquals("agent", editor.snapshot().text());
        assertTrue(editor.snapshot().revision() > draft.revision());
        assertFalse(editor.snapshot().dirty());
    }

    @Test
    void uncertainHandoffRetryKeepsPriorSaveAndVerifiesPublicationWithoutReplacingItAgain()
            throws Exception {
        final var secondFile = new FileEntry("src/second.pbs");
        final var firstPath = Files.writeString(root.resolve(FILE.relativePath()), "first");
        final var secondPath = Files.writeString(root.resolve(secondFile.relativePath()), "second");
        final var syncCalls = new AtomicInteger();
        final var fail = new AtomicBoolean(true);
        final var files =
                RecoverySourceFaults.beforeDirectoryForce(
                        root,
                        () -> {
                            if (syncCalls.incrementAndGet() >= 2 && fail.get()) {
                                throw new UncheckedIOException(
                                        new IOException("Directory sync failed"));
                            }
                        });
        final var fixture = fixture(reader, files);
        final var first = open(fixture.documents(), reader, FILE);
        final var second = open(fixture.documents(), reader, secondFile);
        first.replace(first.snapshot().revision(), 0, 0, "saved ");
        second.replace(second.snapshot().revision(), 0, 0, "pending ");

        var grant = fixture.automation().grant(true);
        fixture.operations().last.finish();
        assertEquals(ControlResult.Status.SAVE_FAILED, grant.toCompletableFuture().join().status());
        assertTrue(fixture.automation().snapshot().manualAllowed());
        assertFalse(first.snapshot().dirty());
        assertTrue(second.snapshot().dirty());
        assertEquals("saved first", Files.readString(firstPath));
        assertEquals("pending second", Files.readString(secondPath));
        final var firstKey = Files.readAttributes(firstPath, BasicFileAttributes.class).fileKey();
        final var secondKey = Files.readAttributes(secondPath, BasicFileAttributes.class).fileKey();

        grant = fixture.automation().grant(true);
        fixture.operations().last.finish();
        assertEquals(ControlResult.Status.SAVE_FAILED, grant.toCompletableFuture().join().status());
        assertTrue(second.snapshot().dirty());
        assertEquals(3, syncCalls.get());

        fail.set(false);
        grant = fixture.automation().grant(true);
        fixture.operations().last.finish();
        assertEquals(ControlResult.Status.GRANTED, grant.toCompletableFuture().join().status());
        assertEquals(4, syncCalls.get());
        assertFalse(first.snapshot().dirty());
        assertFalse(second.snapshot().dirty());
        assertEquals(
                firstKey, Files.readAttributes(firstPath, BasicFileAttributes.class).fileKey());
        assertEquals(
                secondKey, Files.readAttributes(secondPath, BasicFileAttributes.class).fileKey());
    }

    @Test
    void returnDetachesLostOriginsAndFencesUnchangedEditorsAndPreparedAdmissions()
            throws Exception {
        final var deletedFile = new FileEntry("src/deleted.pbs");
        final var unadmittedFile = new FileEntry("src/unadmitted.pbs");
        final var unchangedFile = new FileEntry("src/unchanged.pbs");
        final var removed =
                Files.writeString(root.resolve(deletedFile.relativePath()), "deleted base");
        final var replaced = Files.writeString(root.resolve(FILE.relativePath()), "replaced base");
        final var unadmitted =
                Files.writeString(root.resolve(unadmittedFile.relativePath()), "unadmitted base");
        Files.writeString(root.resolve(unchangedFile.relativePath()), "unchanged base");
        final var fixture = fixture(reader);
        final var docs = fixture.documents();
        final var replacedEditor = open(docs, reader, FILE);
        final var deletedEditor = open(docs, reader, deletedFile);
        final var unadmittedEditor = open(docs, reader, unadmittedFile);
        final var unchangedEditor = open(docs, reader, unchangedFile);
        final var unchanged = unchangedEditor.snapshot();
        final var prepared =
                assertInstanceOf(
                        ProjectDocuments.Prepared.class,
                        docs.prepare(FILE, read(reader, FILE), () -> false));
        final var activity =
                fixture.automation().beginIntegratedActivity().toCompletableFuture().join();
        assertEquals(ControlResult.Status.ACQUIRED, activity.status());
        assertFalse(unchangedEditor.close(unchanged.revision(), false));
        assertThrows(ControlDeniedException.class, () -> docs.open(prepared));
        Files.delete(removed);
        Files.move(replaced, root.resolve("old-main.pbs"));
        Files.writeString(replaced, "replacement");
        Files.createLink(root.resolve("alias.pbs"), unadmitted);

        final var returned =
                fixture.automation()
                        .finishIntegratedActivity(activity.task(), false)
                        .toCompletableFuture();
        assertFalse(returned.isDone());
        fixture.operations().last.finish();
        assertEquals(ControlResult.Status.RETURNED, returned.join().status());
        assertThrows(IllegalStateException.class, () -> docs.open(prepared));
        assertThrows(
                IllegalStateException.class,
                () -> unchangedEditor.replace(unchanged.revision(), 0, 0, "!"));
        assertEquals(unchanged.text(), unchangedEditor.snapshot().text());
        assertFalse(unchangedEditor.snapshot().dirty());
        assertDetached(
                replacedEditor, "replaced base", FILE.relativePath(), Optional.of("replacement"));
        assertDetached(deletedEditor, "deleted base", deletedFile.relativePath(), Optional.empty());
        assertDetached(
                unadmittedEditor,
                "unadmitted base",
                unadmittedFile.relativePath(),
                Optional.of("unadmitted base"));

        final var replacementEditor = open(docs, reader, FILE);
        assertNotEquals(replacedEditor.snapshot().id(), replacementEditor.snapshot().id());
        final var changed =
                replacedEditor.replace(replacedEditor.snapshot().revision(), 0, 0, "draft ");
        assertTrue(replacedEditor.reviewRecoveryConflict(changed.revision()));
        assertEquals(
                SaveStatus.CONFLICT,
                replacedEditor.saveAs(changed.revision(), "src/MAIN.pbs", () -> false).status());
        assertEquals(
                SaveStatus.SAVED,
                replacedEditor
                        .saveAs(changed.revision(), "src/recovered.pbs", () -> false)
                        .status());
        assertEquals("replacement", Files.readString(replaced));
        assertEquals("draft replaced base", Files.readString(root.resolve("src/recovered.pbs")));
    }

    @Test
    void restoreRequiresVerificationBeforeMarkingAnUncertainPublicationClean() throws Exception {
        final var target = Files.writeString(root.resolve(FILE.relativePath()), "base");
        final var syncCalls = new AtomicInteger();
        final var files =
                RecoverySourceFaults.beforeDirectoryForce(
                        root,
                        () -> {
                            syncCalls.incrementAndGet();
                            throw new UncheckedIOException(
                                    new IOException("Directory sync failed"));
                        });
        final var docs = fixture(reader, files).documents();
        final var recovery = docs.recovery().orElseThrow();
        recovery.restore();
        final var editor = open(docs, reader, FILE);
        final var draft = editor.replace(editor.snapshot().revision(), 0, 4, "published draft");
        assertEquals(SaveStatus.UNCERTAIN, editor.save(draft.revision(), () -> false).status());
        final var reference = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, FILE.relativePath());
        final var tab =
                new ProjectDocumentRecovery.Tab(
                        draft.id(), reference, draft.revision(), false, 0, 0, 0, 0);
        final var layout = new ProjectDocumentRecovery.Layout(List.of(tab), draft.id());
        assertEquals(
                ProjectDocumentRecovery.State.DURABLE,
                recovery.publish(recovery.capture(layout)).state());
        docs.dispose();

        final var reopened = fixture(reader, files);
        try {
            final var startup = reopened.documents().recovery().orElseThrow().restore();
            final var restored = startup.editors().values().iterator().next();
            assertEquals(2, syncCalls.get());
            assertTrue(restored.snapshot().dirty());
            assertEquals("published draft", restored.snapshot().text());
            assertEquals("published draft", Files.readString(target));
            assertEquals(
                    ControlResult.Status.DIRTY_DOCUMENTS,
                    reopened.automation()
                            .beginIntegratedActivity()
                            .toCompletableFuture()
                            .join()
                            .status());
        } finally {
            reopened.documents().dispose();
        }
    }

    @Test
    void restoringDetachedUncertaintyCannotReattachToTheOriginalPath() throws Exception {
        final var target = Files.writeString(root.resolve(FILE.relativePath()), "base");
        final var parked = root.resolve("parked.pbs");
        final var files =
                RecoverySourceFaults.beforeDirectoryForce(
                        root,
                        () -> {
                            throw new UncheckedIOException(
                                    new IOException("Directory sync failed"));
                        });
        final var fixture = fixture(reader, files);
        final var documents = fixture.documents();
        final var recovery = documents.recovery().orElseThrow();
        recovery.restore();
        final var editor = open(documents, reader, FILE);
        final var draft = editor.replace(editor.snapshot().revision(), 0, 4, "published draft");
        assertEquals(SaveStatus.UNCERTAIN, editor.save(draft.revision(), () -> false).status());
        Files.move(target, parked);
        Files.writeString(target, "different file");

        final var grant = fixture.automation().grant(true);
        final var reclaimed = fixture.automation().reclaim();
        fixture.operations().last.finish();
        fixture.operations().last.finish();
        assertEquals(ControlResult.Status.CLOSED, grant.toCompletableFuture().join().status());
        assertEquals(
                ControlResult.Status.RETURNED, reclaimed.toCompletableFuture().join().status());
        final var detached = editor.snapshot();
        assertFalse(detached.bound());
        final var tab =
                new ProjectDocumentRecovery.Tab(
                        detached.id(), null, detached.revision(), false, 0, 0, 0, 0);
        final var layout = new ProjectDocumentRecovery.Layout(List.of(tab), detached.id());
        assertEquals(
                ProjectDocumentRecovery.State.DURABLE,
                recovery.publish(recovery.capture(layout)).state());
        documents.dispose();

        Files.delete(target);
        Files.move(parked, target);
        final var reopened = fixture(reader).documents();
        try {
            final var startup = reopened.recovery().orElseThrow().restore();
            final var restored = startup.editors().values().iterator().next();
            assertFalse(restored.snapshot().bound());
            assertEquals("published draft", restored.snapshot().text());
            assertEquals("base", restored.recoveryConflict().orElseThrow().baseText());
            assertEquals(
                    SaveStatus.DESTINATION_REQUIRED,
                    restored.save(restored.snapshot().revision(), () -> false).status());
        } finally {
            reopened.dispose();
        }
    }

    private static void assertDetached(
            Editor editor, String text, String path, Optional<String> diskText) {
        final var document = editor.snapshot();
        assertTrue(document.available());
        assertFalse(document.bound());
        assertTrue(document.dirty());
        assertEquals(text, document.text());
        final var conflict = editor.recoveryConflict().orElseThrow();
        assertEquals(path, conflict.originalPath());
        assertEquals(text, conflict.baseText());
        assertEquals(diskText, conflict.diskText());
    }

    @Test
    void closeInvalidatesAndWaitsForExplicitHandoffSaveWorker() throws Exception {
        final var target = Files.writeString(root.resolve(FILE.relativePath()), "old");
        final var gate = new ReadGate(reader);
        final var fixture = fixture(gate.reader());
        final var editor = open(fixture.documents(), reader, FILE);
        editor.replace(editor.snapshot().revision(), 0, 3, "draft");
        final var granting = fixture.automation().grant(true).toCompletableFuture();
        final var worker = fixture.operations().last;
        gate.arm.set(true);
        try (var executor = Executors.newSingleThreadExecutor()) {
            final var running = executor.submit(worker::finish);
            try {
                assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
                final var closing = fixture.automation().closeAsync().toCompletableFuture();
                assertFalse(closing.isDone());
                gate.release.countDown();
                running.get(5, TimeUnit.SECONDS);
                assertTrue(closing.get(5, TimeUnit.SECONDS).success());
                assertEquals(
                        ControlResult.Status.CLOSED, granting.get(5, TimeUnit.SECONDS).status());
                assertEquals("old", Files.readString(target));
                assertTrue(editor.snapshot().dirty());
            } finally {
                gate.release.countDown();
            }
        }
    }

    @Test
    void hierarchyCreationIsExclusiveAndUndoRequiresOriginalContentAndMetadata() throws Exception {
        final var documents = fixture(reader).documents();
        final var created = documents.create(FILE.relativePath(), "new\n", () -> false);
        assertEquals(SaveStatus.SAVED, created.status(), created::message);
        assertEquals(FileEffect.CREATED, created.effect());
        assertEquals(read(reader, FILE).id(), created.sourceId());
        final var path = root.resolve(FILE.relativePath());
        final var firstMode = Files.getPosixFilePermissions(path);
        final var undo = created.undo().orElseThrow();

        assertEquals(
                SaveStatus.CONFLICT,
                documents.create(FILE.relativePath(), "collision", () -> false).status());
        final var editor = open(documents, reader, FILE);
        final var dirty = editor.replace(editor.snapshot().revision(), 0, 0, "dirty");
        assertEquals(SaveStatus.CONFLICT, documents.undo(undo, () -> false).status());
        assertTrue(editor.close(dirty.revision(), true));
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
        assertEquals(SaveStatus.CONFLICT, documents.undo(undo, () -> false).status());
        Files.setPosixFilePermissions(path, firstMode);
        Files.writeString(path, "external\n");
        assertEquals(SaveStatus.CONFLICT, documents.undo(undo, () -> false).status());
        assertEquals("external\n", Files.readString(path));
        Files.writeString(path, "new\n");

        final var reopened = open(documents, reader, FILE);
        final var undone = documents.undo(undo, () -> false);
        assertEquals(SaveStatus.SAVED, undone.status(), undone::message);
        assertEquals(FileEffect.DELETED, undone.effect());
        assertFalse(reopened.snapshot().available());
        assertFalse(Files.exists(path));
        assertEquals(SaveStatus.STALE, documents.undo(undo, () -> false).status());
    }

    @Test
    void hierarchyDeletionRetiresCleanBufferAndInvalidatesEarlierAdmissionsAndPreviews()
            throws Exception {
        final var path =
                Files.writeString(root.resolve(FILE.relativePath()), "\ufefffirst\r\nlast\r\n");
        final var mode = PosixFilePermissions.fromString("rwxr-----");
        Files.setPosixFilePermissions(path, mode);
        final var original = Files.readAllBytes(path);
        final var documents = fixture(reader).documents();
        final var otherSession = fixture(reader).documents();
        final var editor = open(documents, reader, FILE);
        final var staleOpen =
                assertInstanceOf(
                        ProjectDocuments.Prepared.class,
                        documents.prepare(FILE, read(reader, FILE), () -> false));
        final var preview = deletePreview(documents);
        final var secondPreview = deletePreview(documents);
        assertEquals(FILE.relativePath(), preview.path());
        assertEquals(editor.snapshot().revision(), preview.openRevision().orElseThrow());
        assertEquals(SaveStatus.STALE, otherSession.delete(preview, () -> false).status());

        final var deleted = documents.delete(preview, () -> false);
        assertEquals(SaveStatus.SAVED, deleted.status(), deleted::message);
        assertEquals(FileEffect.DELETED, deleted.effect());
        assertFalse(Files.exists(path));
        assertFalse(editor.snapshot().available());
        assertThrows(IllegalStateException.class, () -> documents.open(staleOpen));

        final var undo = deleted.undo().orElseThrow();
        assertEquals(SaveStatus.STALE, otherSession.undo(undo, () -> false).status());
        Files.writeString(path, "external");
        assertEquals(SaveStatus.CONFLICT, documents.undo(undo, () -> false).status());
        assertEquals("external", Files.readString(path));
        Files.delete(path);
        final var restored = documents.undo(undo, () -> false);
        assertEquals(SaveStatus.SAVED, restored.status(), restored::message);
        assertEquals(FileEffect.RESTORED, restored.effect());
        assertArrayEquals(original, Files.readAllBytes(path));
        assertEquals(mode, Files.getPosixFilePermissions(path));
        assertEquals(SaveStatus.STALE, documents.delete(secondPreview, () -> false).status());
        assertArrayEquals(original, Files.readAllBytes(path));
    }

    @Test
    void hierarchyDeletionPreservesDirtyEditorsAndRejectsChangedDiskAndCancelledWork()
            throws Exception {
        final var path = Files.writeString(root.resolve(FILE.relativePath()), "original");
        final var documents = fixture(reader).documents();
        final var editor = open(documents, reader, FILE);
        final var cleanPreview = deletePreview(documents);
        final var dirty = editor.replace(editor.snapshot().revision(), 0, 0, "draft ");
        assertEquals(SaveStatus.STALE, documents.delete(cleanPreview, () -> false).status());
        final var dirtyPreview = deletePreview(documents);
        assertTrue(dirtyPreview.dirty());
        assertEquals(SaveStatus.CONFLICT, documents.delete(dirtyPreview, () -> false).status());
        assertEquals("draft original", editor.snapshot().text());
        assertEquals("original", Files.readString(path));
        assertTrue(editor.close(dirty.revision(), true));

        final var preview = deletePreview(documents);
        assertEquals(SaveStatus.CANCELLED, documents.delete(preview, () -> true).status());
        Files.move(path, path.resolveSibling("original.pbs"));
        Files.writeString(path, "original");
        assertEquals(SaveStatus.CONFLICT, documents.delete(preview, () -> false).status());
        assertEquals("original", Files.readString(path));
        assertInstanceOf(
                ProjectDocuments.DeleteProblem.class,
                documents.prepareDelete(
                        new ProjectSourceReader.InstalledSource("sdk:missing"), () -> false));
    }

    @Test
    void hierarchyDeletionRejectsAnInFlightSaveAndPreservesBothTheFileAndTheDraft()
            throws Exception {
        final var path = Files.writeString(root.resolve(FILE.relativePath()), "original");
        final var gate = new ReadGate(reader);
        final var documents = fixture(gate.reader()).documents();
        final var editor = open(documents, reader, FILE);
        final var draft = editor.replace(editor.snapshot().revision(), 0, 0, "draft ");
        final var preview = deletePreview(documents);
        gate.arm.set(true);
        try (var workers = Executors.newSingleThreadExecutor()) {
            final var saving = workers.submit(() -> editor.save(draft.revision(), () -> false));
            try {
                assertTrue(gate.entered.await(5, TimeUnit.SECONDS));
                final var deleted = documents.delete(preview, () -> false);
                assertEquals(SaveStatus.BUSY, deleted.status());
                assertEquals(FileEffect.NONE, deleted.effect());
                assertEquals("original", Files.readString(path));
                assertTrue(editor.snapshot().dirty());
            } finally {
                gate.release.countDown();
            }
            assertEquals(SaveStatus.SAVED, saving.get(5, TimeUnit.SECONDS).status());
            assertEquals("draft original", Files.readString(path));
        }
    }

    @Test
    void workspaceEditCreatesDirtyBuffersTogetherAndKeepsAnchoredSaveFormats() throws Exception {
        final var main = Files.writeString(root.resolve(FILE.relativePath()), "keep original\n");
        final var second =
                Files.writeString(root.resolve("src/other.pbs"), "\ufeff😀 original\r\n");
        final var documents = fixture(reader).documents();
        final var editor = open(documents, reader, FILE);
        final var draft = editor.replace(editor.snapshot().revision(), 0, 0, "draft ");
        final var edit =
                new ProjectDocuments.WorkspaceEdit(
                        List.of(draft),
                        List.of(
                                workspaceFile(FILE.relativePath(), draft.text()),
                                workspaceFile("src/other.pbs", "😀 original\n")),
                        cancelled -> true);
        final var preview = workspacePreview(documents, edit);
        assertEquals(List.of(draft), documents.languageDocuments());
        assertEquals(2, preview.files().size());

        final var applied = documents.applyWorkspaceEdit(preview, () -> false);
        assertTrue(applied.success(), applied::toString);
        assertEquals(
                List.of("draft keep updated\n", "😀 updated\n"),
                applied.files().stream().map(file -> file.after().text()).toList());
        assertTrue(applied.files().stream().allMatch(file -> file.after().dirty()));
        assertEquals(draft, applied.files().getFirst().before());
        assertSame(editor, applied.files().getFirst().editor());
        assertEquals("keep original\n", Files.readString(main));
        assertEquals("\ufeff😀 original\r\n", Files.readString(second));
        assertEquals(
                ProjectDocuments.WorkspaceEditStatus.STALE,
                documents.applyWorkspaceEdit(preview, () -> false).status());

        final var opened = applied.files().getLast();
        assertSame(opened.editor(), open(documents, reader, new FileEntry("src/other.pbs")));
        assertTrue(opened.editor().save(opened.after().revision(), () -> false).success());
        assertEquals("\ufeff😀 updated\r\n", Files.readString(second));
    }

    @Test
    void workspaceEditAcceptsAnInsertionAtAnExactUtf16Boundary() throws Exception {
        final var path = Files.writeString(root.resolve(FILE.relativePath()), "😀 original\n");
        final var documents = fixture(reader).documents();
        final var editor = open(documents, reader, FILE);
        final var initial = editor.snapshot();
        final var file =
                new ProjectDocuments.WorkspaceFileEdit(
                        FILE.relativePath(),
                        initial.text(),
                        List.of(new ProjectDocuments.WorkspaceTextEdit(2, 2, "!")));
        final var edit =
                new ProjectDocuments.WorkspaceEdit(
                        List.of(initial), List.of(file), ignored -> true);
        final var applied =
                documents.applyWorkspaceEdit(workspacePreview(documents, edit), () -> false);
        assertTrue(applied.success(), applied::toString);
        assertEquals("😀! original\n", editor.snapshot().text());
        assertEquals("😀 original\n", Files.readString(path));
    }

    @Test
    void invalidOrProtectedWorkspaceTargetPreventsAnyChange() throws Exception {
        final var main = Files.writeString(root.resolve(FILE.relativePath()), "original");
        final var other = Files.writeString(root.resolve("src/other.pbs"), "😀 original");
        final var documents = fixture(reader).documents();
        final var editor = open(documents, reader, FILE);
        final var initial = editor.snapshot();
        final var first = workspaceFile(FILE.relativePath(), initial.text());
        final var valid = workspaceFile("src/other.pbs", "😀 original");
        final var split =
                new ProjectDocuments.WorkspaceFileEdit(
                        valid.path(),
                        valid.text(),
                        List.of(new ProjectDocuments.WorkspaceTextEdit(1, 2, "wrong")));
        final var overlap =
                new ProjectDocuments.WorkspaceFileEdit(
                        valid.path(),
                        valid.text(),
                        List.of(
                                new ProjectDocuments.WorkspaceTextEdit(3, 7, "a"),
                                new ProjectDocuments.WorkspaceTextEdit(6, 8, "b")));
        for (final var invalid : List.of(split, overlap)) {
            assertInstanceOf(
                    ProjectDocuments.WorkspaceEditProblem.class,
                    documents.prepareWorkspaceEdit(
                            new ProjectDocuments.WorkspaceEdit(
                                    List.of(initial), List.of(first, invalid), ignored -> true),
                            () -> false));
        }
        Files.setPosixFilePermissions(other, PosixFilePermissions.fromString("r--r--r--"));
        assertInstanceOf(
                ProjectDocuments.WorkspaceEditProblem.class,
                documents.prepareWorkspaceEdit(
                        new ProjectDocuments.WorkspaceEdit(
                                List.of(initial), List.of(first, valid), ignored -> true),
                        () -> false));
        assertEquals(List.of(initial), documents.languageDocuments());
        assertEquals("original", Files.readString(main));
    }

    @Test
    void workspaceEditRejectsDiskIdentityAndBindingChangesAtApply() throws Exception {
        Files.writeString(root.resolve(FILE.relativePath()), "original");
        final var other = Files.writeString(root.resolve("src/other.pbs"), "original");
        final var documents = fixture(reader).documents();
        final var editor = open(documents, reader, FILE);
        final var initial = editor.snapshot();
        final var edit =
                new ProjectDocuments.WorkspaceEdit(
                        List.of(initial),
                        List.of(
                                workspaceFile(FILE.relativePath(), initial.text()),
                                workspaceFile("src/other.pbs", "original")),
                        ignored -> true);

        final var staleDisk = workspacePreview(documents, edit);
        final var displaced = Files.move(other, root.resolve("old.pbs"));
        Files.writeString(other, "original");
        assertEquals(
                ProjectDocuments.WorkspaceEditStatus.STALE,
                documents.applyWorkspaceEdit(staleDisk, () -> false).status());
        Files.delete(displaced);
        assertEquals(List.of(initial), documents.languageDocuments());

        final var staleRoster = workspacePreview(documents, edit);
        final var opened = open(documents, reader, new FileEntry("src/other.pbs"));
        assertEquals(
                ProjectDocuments.WorkspaceEditStatus.STALE,
                documents.applyWorkspaceEdit(staleRoster, () -> false).status());
        assertTrue(opened.close(opened.snapshot().revision(), false));
        assertEquals(List.of(initial), documents.languageDocuments());

        final var cancelled = workspacePreview(documents, edit);
        assertEquals(
                ProjectDocuments.WorkspaceEditStatus.CANCELLED,
                documents.applyWorkspaceEdit(cancelled, () -> true).status());
        final var superseded = workspacePreview(documents, edit);
        final var draft = editor.replace(initial.revision(), 0, 0, "draft ");
        assertEquals(
                ProjectDocuments.WorkspaceEditStatus.STALE,
                documents.applyWorkspaceEdit(superseded, () -> false).status());
        assertEquals(List.of(draft), documents.languageDocuments());
    }

    @Test
    void projectCloseDuringWorkspaceValidationCancelsBeforePublishingBuffers() throws Exception {
        Files.writeString(root.resolve(FILE.relativePath()), "original");
        Files.writeString(root.resolve("src/other.pbs"), "original");
        final var fixture = fixture(reader);
        final var documents = fixture.documents();
        final var editor = open(documents, reader, FILE);
        final var initial = editor.snapshot();
        final var checking = new CountDownLatch(1);
        final var proceed = new CountDownLatch(1);
        final var edit =
                new ProjectDocuments.WorkspaceEdit(
                        List.of(initial),
                        List.of(
                                workspaceFile(FILE.relativePath(), initial.text()),
                                workspaceFile("src/other.pbs", "original")),
                        cancelled -> {
                            checking.countDown();
                            try {
                                return proceed.await(5, TimeUnit.SECONDS);
                            } catch (InterruptedException stopped) {
                                Thread.currentThread().interrupt();
                                return false;
                            }
                        });
        final var preview = workspacePreview(documents, edit);
        try (var worker = Executors.newSingleThreadExecutor()) {
            final var apply =
                    worker.submit(() -> documents.applyWorkspaceEdit(preview, () -> false));
            try {
                assertTrue(checking.await(5, TimeUnit.SECONDS));
                final var closing = fixture.automation().closeAsync().toCompletableFuture();
                proceed.countDown();
                assertEquals(
                        ProjectDocuments.WorkspaceEditStatus.CANCELLED,
                        apply.get(5, TimeUnit.SECONDS).status());
                assertTrue(closing.get(5, TimeUnit.SECONDS).success());
                assertEquals(List.of(initial), documents.languageDocuments());
            } finally {
                proceed.countDown();
            }
        }
    }

    private static ProjectDocuments.WorkspaceFileEdit workspaceFile(String path, String text) {
        final var offset = text.indexOf("original");
        return new ProjectDocuments.WorkspaceFileEdit(
                path,
                text,
                List.of(
                        new ProjectDocuments.WorkspaceTextEdit(
                                offset, offset + "original".length(), "updated")));
    }

    private static ProjectDocuments.WorkspaceEditPreview workspacePreview(
            ProjectDocuments documents, ProjectDocuments.WorkspaceEdit edit) {
        final var prepared = documents.prepareWorkspaceEdit(edit, () -> false);
        return assertInstanceOf(
                ProjectDocuments.WorkspaceEditPreview.class, prepared, prepared::toString);
    }

    private static ProjectDocuments.DeletePreview deletePreview(ProjectDocuments documents) {
        final var prepared = documents.prepareDelete(FILE, () -> false);
        return assertInstanceOf(ProjectDocuments.DeletePreview.class, prepared, prepared::toString);
    }

    private record Fixture(
            DefaultProjectDocuments documents,
            DefaultAutomationSession automation,
            ControlledOperations operations) {}

    private Fixture fixture(ProjectSourceReader sourceReader) {
        return fixture(sourceReader, new ProjectSourceFileReader(root));
    }

    private Fixture fixture(ProjectSourceReader sourceReader, ProjectSourceFileReader files) {
        final var operations = new ControlledOperations();
        final var automation =
                new DefaultAutomationSession(
                        root,
                        operations,
                        ignored ->
                                new AutomationConnectionLifecycle.Publication() {
                                    @Override
                                    public void publish() {}

                                    @Override
                                    public void activate() {}

                                    @Override
                                    public void invalidate() {}

                                    @Override
                                    public void close() {}
                                });
        final var documents =
                new DefaultProjectDocuments(
                        files, sourceReader, operations, automation, phase -> {});
        automation.registerDocuments(documents.handoff());
        assertTrue(automation.openProjectConnection().success());
        return new Fixture(documents, automation, operations);
    }

    private static Editor open(
            ProjectDocuments documents,
            ProjectSourceReader reader,
            ProjectSourceReader.Request request) {
        final var prepared = documents.prepare(request, read(reader, request), () -> false);
        assertInstanceOf(ProjectDocuments.Prepared.class, prepared, () -> prepared.toString());
        return documents.open((ProjectDocuments.Prepared) prepared);
    }

    private static Snapshot read(ProjectSourceReader reader, ProjectSourceReader.Request request) {
        return assertInstanceOf(Snapshot.class, reader.read(request, () -> false));
    }

    private static final class ReadGate {
        private final ProjectSourceReader delegate;
        final AtomicBoolean arm = new AtomicBoolean();
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        ReadGate(ProjectSourceReader delegate) {
            this.delegate = delegate;
        }

        ProjectSourceReader reader() {
            return (request, cancelled) -> {
                if (arm.getAndSet(false)) {
                    entered.countDown();
                    try {
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(interrupted);
                    }
                }
                return delegate.read(request, cancelled);
            };
        }
    }
}
