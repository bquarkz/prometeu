package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocumentRecovery.Layout;
import p.studio.api.session.ProjectDocumentRecovery.State;
import p.studio.api.session.ProjectDocumentRecovery.Tab;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectDocuments.Editor;
import p.studio.api.session.ProjectDocuments.SaveStatus;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.core.project.RecoverySourceFaults;
import p.studio.core.support.ControlledOperations;

final class DocumentRecoveryTest {
    @TempDir Path temp;
    private static final String FILE = "src/original.pbs";
    private static final CodeDocumentRef REF = new CodeDocumentRef(CodeDocumentRef.Kind.FILE, FILE);
    private static final String SECRET = "private 🛠 unsaved text";
    private static final String BASE = "original\n";
    private static final Layout EMPTY = new Layout(List.of(), null);
    private static final PrivateDocumentJournal.Fault NO_FAULT = phase -> {};

    @BeforeEach
    void platform() {
        assumeTrue(
                "Mac OS X".equals(System.getProperty("os.name")),
                "Current anchored recovery platform");
    }

    @Test
    void movesDirtySourceAcrossDirectoriesAndUndoesWithoutSavingItsDraft() throws Exception {
        var root = project("move-dirty");
        var origin = Files.writeString(root.resolve(FILE), "\ufefforiginal\r\n");
        var destination = Files.createDirectory(root.resolve("other")).resolve("moved.pbs");
        var inode = Files.readAttributes(origin, BasicFileAttributes.class).fileKey();
        try (var session = session(root)) {
            session.recovery().restore();
            var editor = session.open(FILE);
            edit(editor, SECRET);
            var before = editor.snapshot();
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.MovePreview.class,
                            session.documents()
                                    .prepareMove(
                                            new ProjectSourceReader.FileEntry(FILE),
                                            "other/moved.pbs",
                                            () -> false));
            var moved = session.documents().move(preview, () -> false);
            assertEquals(SaveStatus.SAVED, moved.status(), moved::message);
            var after = moved.relocation().orElseThrow().document().orElseThrow();
            assertEquals(after, editor.snapshot());
            assertEquals(before.id(), after.id());
            assertEquals(before.revision(), after.revision());
            assertEquals(SECRET, after.text());
            assertTrue(after.dirty());
            assertNotEquals(before.binding(), after.binding());
            assertFalse(Files.exists(origin));
            assertEquals("\ufefforiginal\r\n", Files.readString(destination));
            assertEquals(
                    inode, Files.readAttributes(destination, BasicFileAttributes.class).fileKey());
            var undo = session.documents().undo(moved.undo().orElseThrow(), () -> false);
            assertEquals(SaveStatus.SAVED, undo.status(), undo::message);
            assertEquals(before.id(), editor.snapshot().id());
            assertEquals(SECRET, editor.snapshot().text());
            assertTrue(editor.snapshot().dirty());
            assertFalse(Files.exists(destination));
            assertEquals(inode, Files.readAttributes(origin, BasicFileAttributes.class).fileKey());
        }
    }

    @Test
    void boundSaveAsPreservesOriginalBytesAndRecoversLaterDraftAtCopy() throws Exception {
        var root = project("bound-copy");
        var origin = Files.writeString(root.resolve(FILE), "\ufefforiginal\r\n");
        var copyPath = "src/copy.pbs";
        try (var session = session(root)) {
            session.recovery().restore();
            var editor = session.open(FILE);
            edit(editor, "saved copy\n");
            var before = editor.snapshot();
            var copied = editor.saveAs(before.revision(), copyPath, () -> false);
            assertEquals(SaveStatus.SAVED, copied.status(), copied::message);
            assertEquals(before.id(), editor.snapshot().id());
            assertNotEquals(before.binding(), editor.snapshot().binding());
            assertFalse(editor.snapshot().dirty());
            assertEquals("\ufefforiginal\r\n", Files.readString(origin));
            assertEquals("\ufeffsaved copy\r\n", Files.readString(root.resolve(copyPath)));
            edit(editor, SECRET);
            ack(
                    session.recovery(),
                    one(editor, new CodeDocumentRef(CodeDocumentRef.Kind.FILE, copyPath)));
        }
        try (var session = session(root)) {
            var editor = session.recovery().restore().editors().values().iterator().next();
            assertEquals(copyPath, editor.snapshot().path());
            assertTrue(editor.snapshot().bound());
            assertTrue(editor.snapshot().dirty());
            assertEquals(SECRET, editor.snapshot().text());
        }
    }

    @Test
    void boundSaveAsKeepsAnEditMadeDuringPublicationAndRecoversItAtCopy() throws Exception {
        var root = project("bound-copy-concurrent");
        var origin = Files.writeString(root.resolve(FILE), BASE);
        var copyPath = "src/copy.pbs";
        var published = new CountDownLatch(1);
        var finishPublication = new CountDownLatch(1);
        var files =
                RecoverySourceFaults.beforeDirectoryForce(
                        root,
                        () -> {
                            published.countDown();
                            try {
                                if (!finishPublication.await(10, TimeUnit.SECONDS)) {
                                    throw new AssertionError(
                                            "Timed out waiting for the concurrent edit");
                                }
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new AssertionError(interrupted);
                            }
                        });
        String id;
        int laterRevision;
        try (var session = session(root, files, reader(files), NO_FAULT);
                var worker = Executors.newVirtualThreadPerTaskExecutor()) {
            session.recovery().restore();
            var editor = session.open(FILE);
            edit(editor, "captured revision\n");
            var captured = editor.snapshot();
            id = captured.id();
            var pending =
                    worker.submit(() -> editor.saveAs(captured.revision(), copyPath, () -> false));
            try {
                assertTrue(
                        published.await(10, TimeUnit.SECONDS),
                        "Save As never reached directory sync");
                edit(editor, SECRET);
                laterRevision = editor.snapshot().revision();
                assertTrue(laterRevision > captured.revision());
            } finally {
                finishPublication.countDown();
            }
            var saved = pending.get(10, TimeUnit.SECONDS);
            assertEquals(SaveStatus.SAVED, saved.status(), saved::message);
            var receipt = saved.receipt().orElseThrow();
            var current = editor.snapshot();
            assertEquals(captured.revision(), receipt.revision());
            assertEquals(id, receipt.id());
            assertEquals(id, current.id());
            assertEquals(receipt.binding(), current.binding());
            assertNotEquals(captured.binding(), current.binding());
            assertEquals(copyPath, current.path());
            assertEquals(laterRevision, current.revision());
            assertEquals(SECRET, current.text());
            assertTrue(current.dirty());
            assertEquals(BASE, Files.readString(origin));
            assertEquals(captured.text(), Files.readString(root.resolve(copyPath)));
        }
        try (var session = session(root)) {
            var editor = session.recovery().restore().editors().get(id);
            assertNotNull(editor);
            var restored = editor.snapshot();
            assertEquals(copyPath, restored.path());
            assertEquals(laterRevision, restored.revision());
            assertEquals(SECRET, restored.text());
            assertTrue(restored.bound());
            assertTrue(restored.dirty());
            assertTrue(editor.recoveryConflict().isEmpty());
        }
    }

    @Test
    void sourceOperationsRequireDurableIntentBeforeChangingDisk() throws Exception {
        var root = project("move-intent-refused");
        var origin = Files.writeString(root.resolve(FILE), BASE);
        var fault = new AtomicBoolean();
        try (var session =
                session(
                        root,
                        phase -> {
                            if (fault.get() && phase == PrivateDocumentJournal.Phase.BEFORE_RENAME)
                                throw new IOException("injected");
                        })) {
            session.recovery().restore();
            var editor = session.open(FILE);
            edit(editor, SECRET);
            var before = editor.snapshot();
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.MovePreview.class,
                            session.documents()
                                    .prepareMove(
                                            new ProjectSourceReader.FileEntry(FILE),
                                            "src/moved.pbs",
                                            () -> false));
            fault.set(true);
            assertNotEquals(
                    SaveStatus.SAVED, session.documents().move(preview, () -> false).status());
            assertNotEquals(
                    SaveStatus.SAVED,
                    editor.saveAs(before.revision(), "src/copy.pbs", () -> false).status());
            assertEquals(before, editor.snapshot());
            assertEquals(BASE, Files.readString(origin));
            assertFalse(Files.exists(root.resolve("src/moved.pbs")));
            assertFalse(Files.exists(root.resolve("src/copy.pbs")));
        }
    }

    @Test
    void uncertainMoveRecoversNewPathAndKeepsDirtyRevision() throws Exception {
        var root = project("uncertain-move");
        var origin = Files.writeString(root.resolve(FILE), BASE);
        var movedPath = "src/moved.pbs";
        var files =
                RecoverySourceFaults.beforeDirectoryForce(
                        root,
                        () -> {
                            throw new UncheckedIOException(
                                    new IOException("injected directory force failure"));
                        });
        String id;
        var journalPublications = new AtomicInteger();
        try (var session =
                session(
                        root,
                        files,
                        reader(files),
                        phase -> {
                            if (phase == PrivateDocumentJournal.Phase.BEFORE_RENAME
                                    && journalPublications.incrementAndGet() > 1) {
                                throw new IOException("injected post-move journal failure");
                            }
                        })) {
            session.recovery().restore();
            var editor = session.open(FILE);
            edit(editor, SECRET);
            id = editor.snapshot().id();
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.MovePreview.class,
                            session.documents()
                                    .prepareMove(
                                            new ProjectSourceReader.FileEntry(FILE),
                                            movedPath,
                                            () -> false));
            var moved = session.documents().move(preview, () -> false);
            assertEquals(SaveStatus.UNCERTAIN, moved.status(), moved::message);
            assertEquals(ProjectDocuments.FileEffect.MOVED, moved.effect());
            assertFalse(editor.snapshot().bound());
        }
        assertFalse(Files.exists(origin));
        assertEquals(BASE, Files.readString(root.resolve(movedPath)));
        try (var session = session(root)) {
            var editor = session.recovery().restore().editors().get(id);
            assertNotNull(editor);
            assertEquals(movedPath, editor.snapshot().path());
            assertTrue(editor.snapshot().bound());
            assertTrue(editor.snapshot().dirty());
            assertEquals(SECRET, editor.snapshot().text());
            assertTrue(editor.recoveryConflict().isEmpty());
        }
    }

    @Test
    void resumesDraftLayoutAndMatchesCleanPositionsToDiskDigest() throws Exception {
        var root = project("views");
        Files.writeString(root.resolve(FILE), BASE);
        String draftId;
        String cleanId;
        long generation;
        try (var session = session(root)) {
            var service = session.recovery();
            assertNull(service.restore().layout());
            var clean = session.open(FILE);
            cleanId = clean.snapshot().id();
            var unnamed = session.documents().createDraft();
            var editStarted = System.nanoTime();
            edit(unnamed, SECRET);
            draftId = unnamed.snapshot().id();
            var layout =
                    new Layout(
                            List.of(
                                    tab(unnamed, null, true, 4, 1, 0, 40),
                                    tab(clean, REF, false, 5, 2, 0, 80)),
                            draftId);
            var first = ack(service, layout);
            var editToAck = System.nanoTime() - editStarted;
            assertTrue(first.lagNanos() >= 0);
            assertTrue(editToAck >= first.lagNanos());
            System.out.printf(
                    "RECOVERY_SMOKE edit_to_ack_nanos=%d capture_to_ack_nanos=%d%n",
                    editToAck, first.lagNanos());
            var moved =
                    new Layout(
                            List.of(tab(clean, REF, true, 5, 1, 7, 85), layout.tabs().getFirst()),
                            cleanId);
            var second = ack(service, moved);
            assertTrue(second.durableGeneration() > first.durableGeneration());
            generation = second.durableGeneration();
            assertEquals(BASE, Files.readString(root.resolve(FILE)));
        }
        try (var session = session(root)) {
            var startup = session.recovery().restore();
            assertEquals(generation, startup.status().durableGeneration());
            assertEquals(
                    List.of(cleanId, draftId),
                    startup.layout().tabs().stream().map(Tab::id).toList());
            assertEquals(cleanId, startup.layout().activeId());
            var clean = startup.layout().tabs().getFirst();
            assertEquals(0, clean.revision());
            assertEquals(5, clean.caret());
            assertEquals(1, clean.anchor());
            assertEquals(85, clean.scrollY());
            assertTrue(clean.pinned());
            var disk =
                    (ProjectSourceReader.Snapshot)
                            session.reader()
                                    .read(new ProjectSourceReader.FileEntry(FILE), () -> false);
            assertEquals(disk.format().sha256(), startup.cleanHashes().get(cleanId));
            var restored = startup.editors().get(draftId).snapshot();
            assertEquals(SECRET, restored.text());
            assertFalse(restored.bound());
            assertTrue(restored.dirty());
            assertEquals(restored.revision(), startup.layout().tabs().getLast().revision());
        }
        var journal = journal(root);
        assertEquals(
                PosixFilePermissions.fromString("rw-------"),
                Files.getPosixFilePermissions(journal));
        assertFalse(Files.exists(root.resolve(".studio/state.json")));
    }

    @Test
    void divergentDraftRequiresReviewAndSurvivesASecondRestartWithOriginalBase() throws Exception {
        var root = project("divergent");
        Files.writeString(root.resolve(FILE), BASE);
        try (var session = session(root)) {
            var recovery = session.recovery();
            recovery.restore();
            var editor = session.open(FILE);
            edit(editor, SECRET);
            ack(recovery, one(editor, REF));
        }
        Files.writeString(root.resolve(FILE), "external\n");
        String recoveredId;
        try (var session = session(root)) {
            var recovery = session.recovery();
            var startup = recovery.restore();
            var editor = startup.editors().values().iterator().next();
            recoveredId = editor.snapshot().id();
            assertFalse(editor.snapshot().bound());
            assertEquals(BASE, editor.recoveryConflict().orElseThrow().baseText());
            assertEquals(
                    "external\n", editor.recoveryConflict().orElseThrow().diskText().orElseThrow());
            int revision = editor.snapshot().revision();
            assertEquals(
                    SaveStatus.CONFLICT,
                    editor.saveAs(revision, "src/copy.pbs", () -> false).status());
            assertFalse(editor.reviewRecoveryConflict(revision + 1));
            assertTrue(editor.reviewRecoveryConflict(revision));
            assertEquals(SaveStatus.CONFLICT, editor.saveAs(revision, FILE, () -> false).status());
            var disk = session.open(FILE);
            assertNotEquals(disk.snapshot().id(), recoveredId);
            ack(
                    recovery,
                    new Layout(
                            List.of(
                                    tab(editor, null, true, 3, 1, 2, 99),
                                    tab(disk, REF, false, 0, 0, 0, 0)),
                            recoveredId));
        }
        try (var session = session(root)) {
            var startup = session.recovery().restore();
            var editor = startup.editors().get(recoveredId);
            assertEquals(SECRET, editor.snapshot().text());
            assertEquals(BASE, editor.recoveryConflict().orElseThrow().baseText());
            assertEquals(
                    "external\n", editor.recoveryConflict().orElseThrow().diskText().orElseThrow());
            assertEquals(
                    SaveStatus.DESTINATION_REQUIRED,
                    editor.save(editor.snapshot().revision(), () -> false).status());
            assertTrue(editor.reviewRecoveryConflict(editor.snapshot().revision()));
            assertEquals(
                    SaveStatus.SAVED,
                    editor.saveAs(editor.snapshot().revision(), "src/copy.pbs", () -> false)
                            .status());
            assertEquals("external\n", Files.readString(root.resolve(FILE)));
            assertEquals(SECRET, Files.readString(root.resolve("src/copy.pbs")));
        }
    }

    @Test
    void sourceReplacementOfEqualBytesAndMissingSourceNeverRegainAuthority() throws Exception {
        var root = project("identity");
        Files.writeString(root.resolve(FILE), BASE);
        try (var session = session(root)) {
            session.recovery().restore();
            var editor = session.open(FILE);
            edit(editor, SECRET);
            ack(session.recovery(), one(editor, REF));
        }
        var replacement = Files.writeString(root.resolve("replacement"), BASE);
        Files.move(replacement, root.resolve(FILE), StandardCopyOption.REPLACE_EXISTING);
        String id;
        try (var session = session(root)) {
            var editor = session.recovery().restore().editors().values().iterator().next();
            id = editor.snapshot().id();
            assertEquals(BASE, editor.recoveryConflict().orElseThrow().diskText().orElseThrow());
        }
        Files.delete(root.resolve(FILE));
        try (var session = session(root)) {
            var editor = session.recovery().restore().editors().get(id);
            assertEquals(SECRET, editor.snapshot().text());
            assertTrue(editor.recoveryConflict().orElseThrow().diskText().isEmpty());
            assertTrue(editor.reviewRecoveryConflict(editor.snapshot().revision()));
            assertEquals(
                    SaveStatus.CONFLICT,
                    editor.saveAs(editor.snapshot().revision(), FILE, () -> false).status());
            assertFalse(Files.exists(root.resolve(FILE)));
        }
    }

    @Test
    void capturedLaterEditUsesVerifiedSavedBaseAndOriginalFormat() throws Exception {
        var root = project("save-then-edit");
        Files.writeString(root.resolve(FILE), "\ufefffirst\r\nline");
        int revision;
        try (var session = session(root)) {
            session.recovery().restore();
            var editor = session.open(FILE);
            edit(editor, "a different length\n\n");
            var saved = editor.save(editor.snapshot().revision(), () -> false);
            assertEquals(SaveStatus.SAVED, saved.status(), saved::message);
            edit(editor, "subsequent edit\n");
            revision = editor.snapshot().revision();
            ack(session.recovery(), one(editor, REF));
        }
        assertEquals("\ufeffa different length\r\n\r\n", Files.readString(root.resolve(FILE)));
        try (var session = session(root)) {
            var editor = session.recovery().restore().editors().values().iterator().next();
            assertEquals("subsequent edit\n", editor.snapshot().text());
            assertEquals(revision, editor.snapshot().revision());
            assertTrue(editor.snapshot().bound());
            assertTrue(editor.snapshot().dirty());
            assertTrue(editor.recoveryConflict().isEmpty());
            assertEquals(SaveStatus.SAVED, editor.save(revision, () -> false).status());
        }
        assertEquals("\ufeffsubsequent edit\r\n", Files.readString(root.resolve(FILE)));
    }

    @Test
    void recordedFirstSavePublicationReconcilesOnlyItsBytesAndKeepsLaterEdit() throws Exception {
        var root = project("record-first-save");
        var local = new ProjectSourceFileReader(root);
        try (var session =
                session(
                        root,
                        local,
                        (request, cancelled) ->
                                new ProjectSourceReader.Problem(
                                        ProjectSourceReader.Issue.UNAVAILABLE),
                        NO_FAULT)) {
            session.recovery().restore();
            var draft = session.documents().createDraft();
            edit(draft, "published revision\n");
            var uncertain = draft.saveAs(draft.snapshot().revision(), FILE, () -> false);
            assertEquals(SaveStatus.UNCERTAIN, uncertain.status(), uncertain::message);
            edit(draft, SECRET);
            ack(session.recovery(), one(draft, null));
        }
        var file = root.resolve(FILE);
        var originalKey = Files.readAttributes(file, BasicFileAttributes.class).fileKey();
        try (var session = session(root)) {
            var editor = session.recovery().restore().editors().values().iterator().next();
            assertTrue(editor.snapshot().bound());
            assertTrue(editor.snapshot().dirty());
            assertEquals(SECRET, editor.snapshot().text());
            assertTrue(editor.recoveryConflict().isEmpty());
            assertEquals("published revision\n", Files.readString(file));
            assertEquals(
                    originalKey, Files.readAttributes(file, BasicFileAttributes.class).fileKey());
        }
    }

    @Test
    void failedDiscardRetainsLiveAndDurableTextThenAcknowledgedDiscardSupersedesOldCapture()
            throws Exception {
        var root = project("discard");
        var fail = new AtomicBoolean();
        String id;
        try (var session =
                session(
                        root,
                        phase -> {
                            if (phase == PrivateDocumentJournal.Phase.AFTER_RENAME && fail.get()) {
                                throw new IOException("injected directory force failure");
                            }
                        })) {
            var service = session.recovery();
            service.restore();
            var editor = session.documents().createDraft();
            id = editor.snapshot().id();
            // The empty unnamed draft is meaningful before any text is typed.
            ack(service, one(editor, null));
            edit(editor, SECRET);
            ack(service, one(editor, null));
            byte[] previous = Files.readAllBytes(journal(root));
            var pending = service.capture(one(editor, null));
            fail.set(true);
            var versions = Map.of(id, editor.snapshot().revision());
            assertEquals(State.DEGRADED, service.discard(EMPTY, versions).state());
            assertTrue(editor.snapshot().available());
            assertEquals(SECRET, editor.snapshot().text());
            assertArrayEquals(previous, Files.readAllBytes(journal(root)));
            fail.set(false);
            var discard = service.discard(EMPTY, versions);
            assertEquals(State.DURABLE, discard.state());
            assertFalse(editor.snapshot().available());
            assertEquals(discard.durableGeneration(), service.publish(pending).durableGeneration());
        }
        try (var session = session(root)) {
            var startup = session.recovery().restore();
            assertEquals(EMPTY, startup.layout());
            assertTrue(startup.editors().isEmpty());
        }
        try (var frames = Files.list(journal(root).getParent())) {
            assertTrue(
                    frames.noneMatch(path ->
                            path.getFileName().toString().startsWith(".document-recovery-")));
        }
    }

    @Test
    void injectedFileForceAndFullVolumeKeepLatestConfirmedGeneration() throws Exception {
        for (var phase :
                List.of(
                        PrivateDocumentJournal.Phase.WRITING,
                        PrivateDocumentJournal.Phase.BEFORE_FILE_FORCE)) {
            var root = project(phase.toString());
            var fail = new AtomicBoolean();
            try (var session =
                    session(
                            root,
                            observed -> {
                                if (observed != phase || !fail.get()) return;
                                if (phase == PrivateDocumentJournal.Phase.WRITING) {
                                    throw new FileSystemException(
                                            null, null, "No space left on device");
                                }
                                throw new IOException("injected file synchronization failure");
                            })) {
                var service = session.recovery();
                service.restore();
                var draft = session.documents().createDraft();
                edit(draft, SECRET);
                var ack = ack(service, one(draft, null));
                var bytes = Files.readAllBytes(journal(root));
                edit(draft, "more local edits");
                fail.set(true);
                var failed = service.publish(service.capture(one(draft, null)));
                assertEquals(State.DEGRADED, failed.state());
                assertEquals(ack.durableGeneration(), failed.durableGeneration());
                assertArrayEquals(bytes, Files.readAllBytes(journal(root)));
                assertEquals("more local edits", draft.snapshot().text());
            }
        }
    }

    @Test
    void rejectsCorruptTruncatedAndUnknownVersionFramesWithoutReplacingEvidence() throws Exception {
        for (int version = 0; version < 3; version++) {
            var root = project("invalid-" + version);
            seed(root);
            byte[] previous = Files.readAllBytes(journal(root));
            byte[] modified;
            if (version == 0) {
                modified = previous.clone();
                modified[modified.length / 2] ^= 0x01;
            } else if (version == 1) {
                modified = Arrays.copyOf(previous, previous.length - 13);
            } else {
                modified = previous.clone();
                ByteBuffer.wrap(modified).putInt(4, 7);
                int contentSize = modified.length - 32;
                var digest =
                        MessageDigest.getInstance("SHA-256")
                                .digest(Arrays.copyOf(modified, contentSize));
                System.arraycopy(digest, 0, modified, contentSize, digest.length);
            }
            Files.write(journal(root), modified);
            try (var session = session(root)) {
                var service = session.recovery();
                var startup = service.restore();
                assertEquals(State.DEGRADED, startup.status().state());
                assertNull(startup.layout());
                assertTrue(startup.editors().isEmpty());
                var draft = session.documents().createDraft();
                edit(draft, "Local editing is still available");
                assertEquals(
                        State.DEGRADED, service.publish(service.capture(one(draft, null))).state());
            }
            assertArrayEquals(modified, Files.readAllBytes(journal(root)));
        }
    }

    @Test
    void recoveryChecksTheSessionRootAndNeverCreatesJournalThroughReplacement() throws Exception {
        var root = project("root-swap");
        var moved = temp.resolve("moved-original");
        var outside = project("remote");
        try (var attempted = session(root)) {
            Files.move(root, moved);
            Files.createSymbolicLink(root, outside);
            assertEquals(State.DEGRADED, attempted.recovery().restore().status().state());
            assertFalse(Files.exists(outside.resolve(".studio")));
            assertFalse(Files.exists(moved.resolve(".studio")));
        }

        var nestedRoot = Files.createDirectories(temp.resolve("ancestor/project"));
        var originalAncestor = temp.resolve("moved-ancestor");
        var mirror = Files.createDirectories(temp.resolve("mirror/project"));
        try (var attempted =
                session(
                        nestedRoot,
                        phase -> {
                            if (phase == PrivateDocumentJournal.Phase.BEFORE_STUDIO_CREATE) {
                                Files.move(nestedRoot.getParent(), originalAncestor);
                                Files.createSymbolicLink(
                                        nestedRoot.getParent(), mirror.getParent());
                            }
                        })) {
            assertEquals(State.DEGRADED, attempted.recovery().restore().status().state());
            assertFalse(Files.exists(mirror.resolve(".studio")));
            assertFalse(Files.exists(originalAncestor.resolve("project/.studio")));
        }
    }

    @Test
    void symlinkedPrivateDirOrFrameNeverBecomesACheckpoint() throws Exception {
        var root = project("symlink");
        var outside = Files.createDirectory(temp.resolve("outside-state"));
        Files.createSymbolicLink(root.resolve(".studio"), outside);
        try (var session = session(root)) {
            assertEquals(State.DEGRADED, session.recovery().restore().status().state());
            try (var entries = Files.list(outside)) {
                assertEquals(0, entries.count());
            }
        }
        Files.delete(root.resolve(".studio"));
        Files.createDirectory(root.resolve(".studio"));
        var outsideText = Files.writeString(outside.resolve("private"), "external");
        Files.createSymbolicLink(journal(root), outsideText);
        try (var session = session(root)) {
            assertEquals(State.DEGRADED, session.recovery().restore().status().state());
        }
        assertEquals("external", Files.readString(outsideText));
    }

    @Test
    void rejectsExtendedAccessGrantsOnFolderAndExistingFrame() throws Exception {
        var inherited = project("inherited-acl");
        var studio = Files.createDirectory(inherited.resolve(".studio"));
        addAcl(studio, "everyone allow list,search,readattr,file_inherit,directory_inherit");
        try (var session = session(inherited)) {
            var service = session.recovery();
            assertEquals(State.DEGRADED, service.restore().status().state());
            var draft = session.documents().createDraft();
            edit(draft, SECRET);
            assertEquals(
                    State.DEGRADED, service.publish(service.capture(one(draft, null))).state());
        }
        try (var entries = Files.list(studio)) {
            assertEquals(0, entries.count());
        }

        var granted = project("current-acl");
        seed(granted);
        var path = journal(granted);
        var bytes = Files.readAllBytes(path);
        addAcl(path, "everyone allow read");
        assertEquals(
                PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(path));
        try (var session = session(granted)) {
            var startup = session.recovery().restore();
            assertEquals(State.DEGRADED, startup.status().state());
            assertTrue(startup.editors().isEmpty());
        }
        assertArrayEquals(bytes, Files.readAllBytes(path));
    }

    private static void addAcl(Path path, String grant) throws InterruptedException, IOException {
        var command =
                new ProcessBuilder("/bin/chmod", "+a", grant, path.toString())
                        .redirectErrorStream(true)
                        .start();
        try {
            assertTrue(command.waitFor(10, TimeUnit.SECONDS));
            var output =
                    new String(command.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, command.exitValue(), output);
        } finally {
            if (command.isAlive()) command.destroyForcibly();
        }
    }

    @Test
    void failedLocalContenderDoesNotReleaseLockToExternalProcess() throws Exception {
        var root = project("lock");
        try (var owner = session(root);
                var localContender = session(root)) {
            assertEquals(State.IDLE, owner.recovery().restore().status().state());
            assertEquals(State.DEGRADED, localContender.recovery().restore().status().state());
            try (var child = child(root, "lock")) {
                assertEquals("blocked", child.read());
                assertEquals(0, child.exit());
            }
            var ownerDraft = owner.documents().createDraft();
            ack(owner.recovery(), one(ownerDraft, null));
        }
        try (var child = child(root, "lock")) {
            assertEquals("acquired", child.read());
            assertEquals(0, child.exit());
        }
    }

    @Test
    void subprocessKillRestoresConfirmedOrIntactLaterCheckpointAtPublicationBoundaries()
            throws Exception {
        for (var phase :
                List.of(
                        "BEFORE_FILE_FORCE",
                        "BEFORE_RENAME",
                        "AFTER_RENAME",
                        "AFTER_DIRECTORY_FORCE",
                        "AFTER_RETIREMENT",
                        "ACK")) {
            var root = project("kill-" + phase);
            seed(root);
            try (var child = child(root, "kill", phase)) {
                assertEquals(phase, child.read());
                child.kill();
            }
            try (var session = session(root)) {
                var startup = session.recovery().restore();
                assertEquals(State.DURABLE, startup.status().state(), phase);
                var draft = startup.editors().values().iterator().next().snapshot();
                var expected =
                        phase.equals("BEFORE_FILE_FORCE") || phase.equals("BEFORE_RENAME")
                                ? SECRET
                                : "later generation";
                assertEquals(expected, draft.text(), phase);
                assertEquals(
                        expected.equals(SECRET) ? 1 : 2,
                        startup.status().durableGeneration(),
                        phase);
            }
            assertFalse(Files.exists(root.resolve(FILE)));
        }
    }

    @Test
    void subprocessKillAfterDiscardOrItsRetirementCannotResurrectText() throws Exception {
        for (var hook : List.of("BEFORE_RENAME", "AFTER_RETIREMENT", "ACK")) {
            var root = project("kill-discard-" + hook);
            seed(root);
            try (var child = child(root, "discard", hook)) {
                assertEquals(hook, child.read());
                child.kill();
            }
            try (var session = session(root)) {
                var startup = session.recovery().restore();
                if (hook.equals("BEFORE_RENAME")) {
                    assertEquals(
                            SECRET, startup.editors().values().iterator().next().snapshot().text());
                } else {
                    assertEquals(EMPTY, startup.layout());
                    assertTrue(startup.editors().isEmpty());
                }
            }
        }
    }

    @Test
    void sourcePublicationWithoutCheckpointedProofRestoresOldUnnamedDraftAfterProcessKill()
            throws Exception {
        var root = project("kill-first-publication");
        seed(root);
        try (var child = child(root, "first")) {
            assertEquals("SOURCE_RENAMED", child.read());
            child.kill();
        }
        var destination = root.resolve(FILE);
        var key = Files.readAttributes(destination, BasicFileAttributes.class).fileKey();
        assertEquals(SECRET, Files.readString(destination));
        try (var session = session(root)) {
            var startup = session.recovery().restore();
            var draft = startup.editors().values().iterator().next().snapshot();
            assertFalse(draft.bound());
            assertEquals(SECRET, draft.text());
        }
        assertEquals(key, Files.readAttributes(destination, BasicFileAttributes.class).fileKey());
        assertEquals(SECRET, Files.readString(destination));
    }

    @Test
    void mixedProjectDiscardKeepsNamedAndInstalledTabMetadataOnly() throws Exception {
        var root = project("mixed-discard");
        Files.writeString(root.resolve(FILE), BASE);
        try (var session = session(root)) {
            var service = session.recovery();
            service.restore();
            var draft = session.documents().createDraft();
            var named = session.open(FILE);
            edit(named, SECRET);
            var ref = new CodeDocumentRef(CodeDocumentRef.Kind.INSTALLED, "core:example");
            var readonly = new Tab("sdk-example", ref, 0, true, 3, 2, 1, 10);
            ack(
                    service,
                    new Layout(
                            List.of(
                                    tab(draft, null, true, 0, 0, 0, 0),
                                    tab(named, REF, true, 1, 0, 0, 0),
                                    readonly),
                            draft.snapshot().id()));
            var kept = new Tab(named.snapshot().id(), REF, 0, true, 0, 0, 0, 0);
            var remaining = new Layout(List.of(kept, readonly), kept.id());
            assertEquals(
                    State.DURABLE,
                    service.discard(
                                    remaining,
                                    Map.of(
                                            named.snapshot().id(), named.snapshot().revision(),
                                            draft.snapshot().id(), draft.snapshot().revision()))
                            .state());
        }
        try (var session = session(root)) {
            var startup = session.recovery().restore();
            assertEquals(2, startup.layout().tabs().size());
            assertTrue(startup.editors().isEmpty());
            assertEquals(REF, startup.layout().tabs().getFirst().source());
            assertTrue(startup.layout().tabs().stream().allMatch(Tab::pinned));
        }
        assertEquals(BASE, Files.readString(root.resolve(FILE)));
    }

    private Path project(String name) throws IOException {
        var root = Files.createDirectory(temp.resolve(name)).toRealPath();
        Files.createDirectory(root.resolve("src"));
        return root;
    }

    private static Path journal(Path root) {
        return root.resolve(".studio").resolve(PrivateDocumentJournal.CURRENT);
    }

    private static void seed(Path root) {
        try (var session = session(root)) {
            session.recovery().restore();
            var editor = session.documents().createDraft();
            edit(editor, SECRET);
            ack(session.recovery(), one(editor, null));
        }
    }

    private static ProjectDocumentRecovery.Status ack(
            ProjectDocumentRecovery service, Layout layout) {
        var captured = service.capture(layout);
        var receipt = service.publish(captured);
        assertEquals(State.DURABLE, receipt.state(), receipt::toString);
        assertEquals(captured.generation(), receipt.durableGeneration());
        return receipt;
    }

    private static Tab tab(
            Editor editor,
            CodeDocumentRef source,
            boolean pinned,
            int caret,
            int anchor,
            double x,
            double y) {
        var current = editor.snapshot();
        return new Tab(current.id(), source, current.revision(), pinned, caret, anchor, x, y);
    }

    private static Layout one(Editor editor, CodeDocumentRef ref) {
        return new Layout(List.of(tab(editor, ref, false, 0, 0, 0, 0)), editor.snapshot().id());
    }

    private static void edit(Editor editor, String text) {
        var current = editor.snapshot();
        editor.replace(current.revision(), 0, current.text().length(), text);
    }

    private record Session(DefaultProjectDocuments documents, ProjectSourceReader reader)
            implements AutoCloseable {
        ProjectDocumentRecovery recovery() {
            return documents.recovery().orElseThrow();
        }

        Editor open(String path) {
            var request = new ProjectSourceReader.FileEntry(path);
            var snapshot = (ProjectSourceReader.Snapshot) reader.read(request, () -> false);
            var prepared = documents.prepare(request, snapshot, () -> false);
            return documents.open(
                    assertInstanceOf(
                            ProjectDocuments.Prepared.class, prepared, prepared::toString));
        }

        @Override
        public void close() {
            documents.dispose();
        }
    }

    private static Session session(Path root) {
        return session(root, NO_FAULT);
    }

    private static Session session(Path root, PrivateDocumentJournal.Fault fault) {
        var files = new ProjectSourceFileReader(root);
        return session(root, files, reader(files), fault);
    }

    private static ProjectSourceReader reader(ProjectSourceFileReader files) {
        return (request, cancelled) ->
                request instanceof ProjectSourceReader.FileEntry file
                        ? files.read(file.relativePath(), "pbs", cancelled)
                        : new ProjectSourceReader.Problem(ProjectSourceReader.Issue.NOT_ADMITTED);
    }

    private static Session session(
            Path root,
            ProjectSourceFileReader files,
            ProjectSourceReader reader,
            PrivateDocumentJournal.Fault fault) {
        var operations = new ControlledOperations();
        var automation = new DefaultAutomationSession(root, operations);
        var documents = new DefaultProjectDocuments(files, reader, operations, automation, fault);
        automation.registerDocuments(documents.handoff());
        return new Session(documents, reader);
    }

    private static ChildProcess child(Path root, String mode, String... extra) throws Exception {
        var classpath = new LinkedHashSet<String>();
        for (ClassLoader loader = DocumentRecoveryTest.class.getClassLoader();
                loader != null;
                loader = loader.getParent()) {
            if (loader instanceof URLClassLoader urls) {
                for (var url : urls.getURLs()) {
                    if (url.getProtocol().equals("file"))
                        classpath.add(Path.of(url.toURI()).toString());
                }
            }
        }
        for (var type :
                List.of(
                        DocumentRecoveryTest.class,
                        DefaultProjectDocuments.class,
                        ProjectDocuments.class,
                        Assertions.class,
                        AssertionFailedError.class)) {
            classpath.add(
                    Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                            .toString());
        }
        var command =
                new ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "--enable-native-access=ALL-UNNAMED",
                                "-cp",
                                String.join(File.pathSeparator, classpath),
                                RecoveryChild.class.getName(),
                                root.toString(),
                                mode));
        command.addAll(List.of(extra));
        // Stdout carries the child protocol. Keep JVM startup diagnostics on stderr.
        return new ChildProcess(
                new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start());
    }

    private record ChildProcess(Process process) implements AutoCloseable {
        String read() throws Exception {
            try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
                var line =
                        worker.submit(() ->
                                new BufferedReader(
                                                new InputStreamReader(
                                                        process.getInputStream(),
                                                        StandardCharsets.UTF_8))
                                        .readLine());
                try {
                    return line.get(20, TimeUnit.SECONDS);
                } finally {
                    if (!line.isDone()) process.destroyForcibly();
                }
            }
        }

        void kill() throws InterruptedException {
            assertTrue(process.isAlive(), "The child must be alive at the crash boundary");
            process.destroyForcibly();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            assertNotEquals(0, process.exitValue());
        }

        int exit() throws InterruptedException {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS));
            return process.exitValue();
        }

        @Override
        public void close() throws InterruptedException {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
            }
        }
    }

    public static final class RecoveryChild {
        public static void main(String[] args) {
            var root = Path.of(args[0]);
            if (args[1].equals("lock")) {
                try (var session = session(root)) {
                    var state = session.recovery().restore().status().state();
                    System.out.println(state == State.DEGRADED ? "blocked" : "acquired");
                }
                return;
            }
            if (args[1].equals("first")) {
                var files =
                        RecoverySourceFaults.beforeDirectoryForce(
                                root, () -> park("SOURCE_RENAMED"));
                try (var session = session(root, files, reader(files), NO_FAULT)) {
                    var editor = session.recovery().restore().editors().values().iterator().next();
                    editor.saveAs(editor.snapshot().revision(), FILE, () -> false);
                }
                throw new AssertionError("Expected the source publication boundary");
            }
            var boundary = args[2];
            try (var session =
                    session(
                            root,
                            phase -> {
                                if (phase.name().equals(boundary)) park(boundary);
                            })) {
                var service = session.recovery();
                var editor = service.restore().editors().values().iterator().next();
                if (args[1].equals("discard")) {
                    var version = editor.snapshot();
                    var result = service.discard(EMPTY, Map.of(version.id(), version.revision()));
                    if (result.state() != State.DURABLE) throw new AssertionError(result);
                } else {
                    edit(editor, "later generation");
                    ack(service, one(editor, null));
                }
                if (boundary.equals("ACK")) park(boundary);
            }
            throw new AssertionError("Expected the requested crash boundary");
        }

        private static void park(String boundary) {
            System.out.println(boundary);
            System.out.flush();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException stopped) {
                throw new AssertionError(stopped);
            }
        }
    }
}
