package p.studio.document.impl;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.document.api.*;
import p.vfs.api.*;

final class DocumentBehaviorTest {
    private static final Path PATH = Path.of("main.pbs");
    private static final DocumentKey KEY = new DocumentKey("project", PATH);

    @Test
    void unchangedReconciliationDoesNotInvalidateDocumentStamp() throws Exception {
        var vfs = new MemoryVfs("same".getBytes(StandardCharsets.UTF_8));
        try (var session = session(vfs, new Publisher(vfs))) {
            var document = (DefaultTextDocument) session.open(KEY);
            var stamp = document.stateStamp();
            document.reconcile();
            assertEquals(stamp, document.stateStamp());
        }
    }

    @Test
    void changesDescribeNormalizedAcceptedTextInUtf16() throws Exception {
        var vfs = new MemoryVfs("a😀z".getBytes(StandardCharsets.UTF_8));
        try (var session = session(vfs, new Publisher(vfs))) {
            var document = session.open(KEY);
            var changes = new ArrayList<DocumentChange>();
            var observation = document.observeChangesWithSnapshot(changes::add);
            assertEquals("a😀z", observation.snapshot().text());
            assertTrue(document.replace(observation.snapshot().revision(), "a😁\r\nz"));
            assertEquals(1, changes.size());
            var change = changes.get(0);
            assertEquals(1, change.offset());
            assertEquals("😀", change.removedText());
            assertEquals("😁\n", change.insertedText());
            assertFalse(change.reset());
            assertEquals(observation.snapshot().revision(), change.previousRevision());
            assertEquals(document.snapshot().revision(), change.revision());
            assertTrue(document.replace(change.revision(), "a😁\nz"));
            assertEquals(1, changes.size());
            observation.subscription().close();
        }
    }

    @Test
    void staleSaveDoesNotPublish() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        var publisher = new Publisher(vfs);
        try (var session = session(vfs, publisher)) {
            var document = session.open(KEY);
            var revision = document.snapshot().revision();
            assertTrue(document.replace(revision, "draft\n"));
            assertEquals(SaveResult.CONFLICT, document.save(revision, true));
            assertEquals(0, publisher.writes);
            assertEquals("draft\n", document.snapshot().text());
            assertTrue(document.snapshot().dirty());
        }
    }

    @Test
    void bomIsPreservedAndInvalidUtf8IsRejected() throws Exception {
        var bytes = "\ufefforiginal\n".getBytes(StandardCharsets.UTF_8);
        var vfs = new MemoryVfs(bytes);
        var publisher = new Publisher(vfs);
        try (var session = session(vfs, publisher)) {
            var document = session.open(KEY);
            assertEquals("original\n", document.snapshot().text());
            assertTrue(document.replace(document.snapshot().revision(), "edited\n"));
            assertEquals(SaveResult.SAVED, document.save(document.snapshot().revision(), true));
            assertArrayEquals("\ufeffedited\n".getBytes(StandardCharsets.UTF_8), vfs.bytes);
        }
        var invalid = new MemoryVfs(new byte[] {(byte) 0xc3, 0x28});
        try (var session = session(invalid, new Publisher(invalid))) {
            assertThrows(IOException.class, () -> session.open(KEY));
        }
    }

    @Test
    void enforcesSourceSizeLimit() throws Exception {
        var limit = 4 * 1024 * 1024;
        var valid = new MemoryVfs(new byte[limit]);
        try (var session = session(valid, new Publisher(valid))) {
            assertEquals(limit, session.open(KEY).snapshot().text().length());
        }
        var tooLarge = new MemoryVfs(new byte[limit + 1]);
        try (var session = session(tooLarge, new Publisher(tooLarge))) {
            assertThrows(IOException.class, () -> session.open(KEY));
        }
    }

    @Test
    void copyPreparationFailurePreservesDraftAndSource() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        var publisher = new Publisher(vfs);
        try (var session = session(vfs, publisher)) {
            var document = session.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            assertThrows(
                    IOException.class,
                    () ->
                            document.saveCopy(
                                    document.snapshot().revision(),
                                    new DocumentKey("project", Path.of("copy.pbs")),
                                    true));
            assertEquals("draft\n", document.snapshot().text());
            assertTrue(document.snapshot().dirty());
            assertEquals("original\n", new String(vfs.bytes, StandardCharsets.UTF_8));
        }
    }

    @Test
    void draftSurvivesReopeningAndDiscardPreventsRecovery() throws Exception {
        var vfs = new MemoryVfs("disk\n".getBytes(StandardCharsets.UTF_8));
        var store = new MemoryDrafts();
        var publisher = new Publisher(vfs);
        try (var first = session(vfs, publisher, store)) {
            var document = first.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
        }
        try (var second = session(vfs, publisher, store)) {
            var document = second.open(KEY);
            assertEquals("draft\n", document.snapshot().text());
            assertTrue(document.snapshot().dirty());
            document.discard();
        }
        try (var third = session(vfs, publisher, store)) {
            assertEquals("disk\n", third.open(KEY).snapshot().text());
            assertFalse(third.open(KEY).snapshot().dirty());
        }
    }

    @Test
    void unexpectedDraftStoreFailureIsObservableAndDoesNotHangPublication() throws Exception {
        var vfs = new MemoryVfs("disk\n".getBytes(StandardCharsets.UTF_8));
        DraftStore failing =
                new DraftStore() {
                    public Optional<Draft> load(DocumentKey key) {
                        return Optional.empty();
                    }

                    public void save(DocumentKey key, Draft draft) {
                        throw new IllegalStateException("injected");
                    }

                    public void remove(DocumentKey key) {}
                };
        var publisher = new Publisher(vfs);
        var session = session(vfs, publisher, failing);
        try {
            var document = session.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            assertThrows(
                    IOException.class, () -> document.save(document.snapshot().revision(), true));
            assertEquals("draft\n", document.snapshot().text());
            assertNotNull(document.snapshot().recoveryError());
            assertEquals(0, publisher.writes);
        } finally {
            assertThrows(UncheckedIOException.class, session::close);
        }
    }

    @Test
    void rejectedDraftWorkerPreservesAcceptedRevisionAndBlocksPublication() throws Exception {
        var vfs = new MemoryVfs("disk\n".getBytes(StandardCharsets.UTF_8));
        var publisher = new Publisher(vfs);
        var session = session(vfs, publisher);
        var document = (DefaultTextDocument) session.open(KEY);
        var worker = DefaultTextDocument.class.getDeclaredField("draftWorker");
        worker.setAccessible(true);
        ((ExecutorService) worker.get(document)).shutdown();
        var revision = document.snapshot().revision();
        assertTrue(document.replace(revision, "draft\n"));
        var state = document.snapshot();
        assertEquals("draft\n", state.text());
        assertEquals(revision + 1, state.revision());
        assertNotNull(state.recoveryError());
        assertThrows(IOException.class, () -> document.save(state.revision(), true));
        assertEquals(0, publisher.writes);
        assertThrows(UncheckedIOException.class, session::close);
    }

    @Test
    void journalFailurePreventsPublication() throws Exception {
        var vfs = new MemoryVfs("disk\n".getBytes(StandardCharsets.UTF_8));
        var durable = new MemoryDrafts();
        DraftStore failing =
                new DraftStore() {
                    public Optional<Draft> load(DocumentKey key) {
                        return durable.load(key);
                    }

                    public void save(DocumentKey key, Draft draft) throws IOException {
                        if (draft.pending() != null) throw new IOException("journal unavailable");
                        durable.save(key, draft);
                    }

                    public void remove(DocumentKey key) {
                        durable.remove(key);
                    }
                };
        var publisher = new Publisher(vfs);
        var session = session(vfs, publisher, failing);
        try {
            var document = session.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            assertThrows(
                    IOException.class, () -> document.save(document.snapshot().revision(), true));
            assertEquals(0, publisher.writes);
            assertEquals("draft\n", durable.load(KEY).orElseThrow().text());
        } finally {
            assertThrows(UncheckedIOException.class, session::close);
        }
    }

    @Test
    void externalConflictRequiresCurrentDecision() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        try (var session = session(vfs, new Publisher(vfs))) {
            var document = session.open(KEY);
            vfs.update("external\n");
            session.reconcileAll().get(5, TimeUnit.SECONDS);
            assertEquals("external\n", document.snapshot().text());
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            vfs.update("other\n");
            session.reconcileAll().get(5, TimeUnit.SECONDS);
            assertTrue(document.snapshot().conflict());
            assertEquals("draft\n", document.snapshot().text());
            var reviewed = document.snapshot().revision();
            vfs.update("latest\n");
            assertFalse(document.resolve(reviewed, ConflictResolution.LOAD_EXTERNAL));
            session.reconcileAll().get(5, TimeUnit.SECONDS);
            assertTrue(
                    document.resolve(
                            document.snapshot().revision(), ConflictResolution.LOAD_EXTERNAL));
            assertEquals("latest\n", document.snapshot().text());
            assertFalse(document.snapshot().dirty());
            assertTrue(document.replace(document.snapshot().revision(), "draft again\n"));
            vfs.update("new base\n");
            session.reconcileAll().get(5, TimeUnit.SECONDS);
            assertTrue(
                    document.resolve(
                            document.snapshot().revision(), ConflictResolution.KEEP_LOCAL));
            assertEquals("new base\n", document.snapshot().baseText());
            assertEquals("draft again\n", document.snapshot().text());
            assertTrue(document.snapshot().dirty());
        }
    }

    @Test
    void readonlyDocumentFollowsSourceAndRejectsEdits() throws Exception {
        var vfs = new MemoryVfs("first\n".getBytes(StandardCharsets.UTF_8));
        try (var session =
                new DefaultDocumentSession(
                        Map.of("project", new DocumentOrigin(vfs, true, null, ignored -> {})),
                        new MemoryDrafts())) {
            var document = session.open(KEY);
            assertTrue(document.snapshot().readOnly());
            assertEquals(SaveResult.READ_ONLY, document.save(document.snapshot().revision(), true));
            assertThrows(
                    IllegalStateException.class,
                    () -> document.replace(document.snapshot().revision(), "edit"));
            vfs.update("second\n");
            session.reconcileAll().get(5, TimeUnit.SECONDS);
            assertEquals("second\n", document.snapshot().text());
        }
    }

    @Test
    void uncertainSaveIsNotRepublishedAfterRestart() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        var store = new MemoryDrafts();
        var publisher =
                new Publisher(vfs) {
                    public Publication publish(
                            DocumentKey key,
                            VfsEntry expected,
                            byte[] base,
                            byte[] bytes,
                            byte[] receipt,
                            PublicationJournal journal)
                            throws IOException {
                        super.publish(key, expected, base, bytes, receipt, journal);
                        return new Publication(PublicationStatus.UNCERTAIN);
                    }

                    public Publication reconcile(DocumentKey key, byte[] receipt) {
                        return new Publication(PublicationStatus.APPLIED);
                    }
                };
        try (var first = session(vfs, publisher, store)) {
            var document = first.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            assertEquals(SaveResult.UNCERTAIN, document.save(document.snapshot().revision(), true));
        }
        try (var second = session(vfs, publisher, store)) {
            var document = second.open(KEY);
            assertTrue(document.snapshot().uncertain());
            assertEquals(SaveResult.UNCERTAIN, document.save(document.snapshot().revision(), true));
            assertEquals(1, publisher.writes);
            assertThrows(
                    ExecutionException.class, () -> second.reconcileAll().get(5, TimeUnit.SECONDS));
            assertEquals(SaveResult.SAVED, document.reconcilePublication());
            assertFalse(document.snapshot().dirty());
            assertEquals(1, publisher.writes);
        }
    }

    @Test
    void missingSourceRecoveryPreservesDraftAndRequiresConflictDecisionOnReappearance()
            throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        var store = new MemoryDrafts();
        var publisher = new Publisher(vfs);
        try (var first = session(vfs, publisher, store)) {
            var document = first.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
        }
        vfs.present = false;
        try (var second = session(vfs, publisher, store)) {
            var document = second.openRecovery(KEY);
            assertEquals("draft\n", document.snapshot().text());
            assertTrue(document.snapshot().unavailable());
            assertEquals(
                    SaveResult.UNAVAILABLE, document.save(document.snapshot().revision(), true));
            vfs.present = true;
            vfs.revision++;
            sessionBarrier(second);
            assertTrue(document.snapshot().conflict());
            assertEquals("draft\n", document.snapshot().text());
        }
    }

    @Test
    void degradedObservationDoesNotInferDeletion() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        var store = new MemoryDrafts();
        var publisher = new Publisher(vfs);
        try (var first = session(vfs, publisher, store)) {
            var document = first.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
        }
        vfs.degraded = true;
        try (var second = session(vfs, publisher, store)) {
            var document = second.openRecovery(KEY);
            assertEquals("draft\n", document.snapshot().text());
            assertTrue(document.snapshot().unavailable());
            assertFalse(document.snapshot().closed());
            assertEquals(
                    SaveResult.UNAVAILABLE, document.save(document.snapshot().revision(), true));
        }
    }

    @Test
    void deletionPreservesDraftForReopening() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        try (var session = session(vfs, new Publisher(vfs))) {
            var document = session.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            vfs.refreshAction = () -> vfs.present = false;
            sessionBarrier(session);
            assertTrue(document.snapshot().closed());
            vfs.refreshAction = () -> {};
            vfs.present = true;
            vfs.revision++;
            var reopened = session.open(KEY);
            assertEquals("draft\n", reopened.snapshot().text());
            assertTrue(reopened.snapshot().dirty());
        }
    }

    private static void sessionBarrier(DefaultDocumentSession session) throws Exception {
        session.reconcileAll().get(5, TimeUnit.SECONDS);
    }

    @Test
    void editingDuringPublicationLeavesLaterRevisionDirty() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var publisher =
                new Publisher(vfs) {
                    public Publication publish(
                            DocumentKey key,
                            VfsEntry expected,
                            byte[] base,
                            byte[] bytes,
                            byte[] receipt,
                            PublicationJournal journal)
                            throws IOException {
                        started.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS))
                                throw new IOException("timeout");
                        } catch (InterruptedException error) {
                            throw new IOException(error);
                        }
                        return super.publish(key, expected, base, bytes, receipt, journal);
                    }
                };
        try (var session = session(vfs, publisher);
                var executor = Executors.newSingleThreadExecutor()) {
            var document = session.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "first\n"));
            var saving = executor.submit(() -> document.save(document.snapshot().revision(), true));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> sessionBarrier(session));
            assertTrue(document.replace(document.snapshot().revision(), "later\n"));
            release.countDown();
            assertEquals(SaveResult.SAVED, saving.get(5, TimeUnit.SECONDS));
            assertEquals("first\n", new String(vfs.bytes, StandardCharsets.UTF_8));
            assertEquals("later\n", document.snapshot().text());
            assertTrue(document.snapshot().dirty());
        } finally {
            release.countDown();
        }
    }

    @Test
    void sceneShapedDocumentKeepsConsecutiveEditsWhilePublicationIsBlocked() throws Exception {
        var original = "{\"gameObjects\":[],\"authoredTilemaps\":[]}";
        var first = "{\"gameObjects\":[],\"authoredTilemaps\":[{\"cells\":[1]}]}";
        var later = "{\"gameObjects\":[],\"authoredTilemaps\":[{\"cells\":[1,2]}]}";
        var vfs = new MemoryVfs(original.getBytes(StandardCharsets.UTF_8));
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var publisher =
                new Publisher(vfs) {
                    @Override
                    public Publication publish(
                            DocumentKey key,
                            VfsEntry expected,
                            byte[] base,
                            byte[] bytes,
                            byte[] receipt,
                            PublicationJournal journal)
                            throws IOException {
                        started.countDown();
                        try {
                            if (!release.await(5, TimeUnit.SECONDS))
                                throw new IOException("timeout");
                        } catch (InterruptedException error) {
                            Thread.currentThread().interrupt();
                            throw new IOException(error);
                        }
                        return super.publish(key, expected, base, bytes, receipt, journal);
                    }
                };
        try (var session = session(vfs, publisher);
                var executor = Executors.newSingleThreadExecutor()) {
            var document = session.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), first));
            var saving = executor.submit(() -> document.save(document.snapshot().revision(), true));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertTrue(document.replace(document.snapshot().revision(), later));
            release.countDown();
            assertEquals(SaveResult.SAVED, saving.get(5, TimeUnit.SECONDS));
            assertEquals(first, new String(vfs.bytes, StandardCharsets.UTF_8));
            assertEquals(later, document.snapshot().text());
            assertTrue(document.snapshot().dirty());
            assertEquals(SaveResult.SAVED, document.save(document.snapshot().revision(), true));
            assertEquals(later, new String(vfs.bytes, StandardCharsets.UTF_8));
            assertFalse(document.snapshot().dirty());
        } finally {
            release.countDown();
        }
    }

    @Test
    void existingTextDocumentRejectsSceneLargerThanFourMebibytes() throws Exception {
        var scene =
                "{\"gameObjects\":[],\"authoredTilemaps\":[],\"padding\":\""
                        + "x".repeat(4 * 1024 * 1024)
                        + "\"}";
        var vfs = new MemoryVfs(scene.getBytes(StandardCharsets.UTF_8));
        try (var session = session(vfs, new Publisher(vfs))) {
            assertThrows(IOException.class, () -> session.open(KEY));
        }
    }

    @Test
    void originCanAdmitLargerStructuredDocumentWithoutChangingDefaultLimit() throws Exception {
        var scene =
                "{\"gameObjects\":[],\"authoredTilemaps\":[],\"padding\":\""
                        + "x".repeat(4 * 1024 * 1024)
                        + "\"}";
        var vfs = new MemoryVfs(scene.getBytes(StandardCharsets.UTF_8));
        var publisher = new Publisher(vfs);
        var origin =
                new DocumentOrigin(
                        vfs,
                        false,
                        publisher,
                        ignored -> {},
                        path ->
                                path.equals(PATH)
                                        ? 8L * 1024 * 1024
                                        : DocumentOrigin.DEFAULT_TEXT_BYTE_LIMIT);
        try (var session =
                new DefaultDocumentSession(Map.of("project", origin), new MemoryDrafts())) {
            var document = session.open(KEY);
            assertEquals(scene, document.snapshot().text());
            var edited = scene.replace("authoredTilemaps", "authoredTilemaps2");
            assertTrue(document.replace(document.snapshot().revision(), edited));
            assertEquals(SaveResult.SAVED, document.save(document.snapshot().revision(), true));
            assertEquals(edited, new String(vfs.bytes, StandardCharsets.UTF_8));
            assertFalse(document.snapshot().dirty());
        }
        var defaultOrigin = new DocumentOrigin(vfs, false, publisher, ignored -> {});
        assertEquals(4L * 1024 * 1024, defaultOrigin.limitFor(PATH));
    }

    @Test
    void largeStructuredDraftCanBeRecoveredFromFileStore(@TempDir Path temporary) throws Exception {
        var text = "{\"gameObjects\":[],\"padding\":\"" + "x".repeat(4 * 1024 * 1024) + "\"}";
        var vfs = new MemoryVfs("{\"gameObjects\":[]}".getBytes(StandardCharsets.UTF_8));
        var origin =
                new DocumentOrigin(
                        vfs, false, new Publisher(vfs), ignored -> {}, ignored -> 8L * 1024 * 1024);
        var drafts = new FileDraftStore(temporary.resolve("drafts"));
        try (var first = new DefaultDocumentSession(Map.of("project", origin), drafts)) {
            var document = first.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), text));
        }
        try (var reopened = new DefaultDocumentSession(Map.of("project", origin), drafts)) {
            var document = reopened.open(KEY);
            assertEquals(text, document.snapshot().text());
            assertTrue(document.snapshot().dirty());
        }
    }

    @Test
    void copyRequiresApprovalAndDoesNotReplaceExistingDestination() throws Exception {
        var vfs = new MemoryVfs("original\r\n".getBytes(StandardCharsets.UTF_8));
        var publisher = new CopyPublisher(vfs, PublicationStatus.APPLIED);
        var destination = new DocumentKey("project", Path.of("copy.pbs"));
        try (var session = session(vfs, publisher)) {
            var document = session.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            assertEquals(
                    SaveResult.CONVERSION_REQUIRED,
                    document.saveCopy(document.snapshot().revision(), destination, false));
            vfs.copies.put(destination.path(), "untouched".getBytes(StandardCharsets.UTF_8));
            assertEquals(
                    SaveResult.CONFLICT,
                    document.saveCopy(document.snapshot().revision(), destination, true));
            assertEquals(0, publisher.copies);
            vfs.copies.clear();
            assertEquals(
                    SaveResult.SAVED,
                    document.saveCopy(document.snapshot().revision(), destination, true));
            assertEquals(
                    "draft\n",
                    new String(vfs.copies.get(destination.path()), StandardCharsets.UTF_8));
            assertEquals("original\r\n", new String(vfs.bytes, StandardCharsets.UTF_8));
            assertTrue(document.snapshot().dirty());
        }
    }

    @Test
    void uncertainCopyCannotBePublishedTwiceAfterRestart() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        var store = new MemoryDrafts();
        var publisher = new CopyPublisher(vfs, PublicationStatus.UNCERTAIN);
        var destination = new DocumentKey("project", Path.of("copy.pbs"));
        try (var first = session(vfs, publisher, store)) {
            var document = first.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            assertEquals(
                    SaveResult.UNCERTAIN,
                    document.saveCopy(document.snapshot().revision(), destination, true));
        }
        try (var second = session(vfs, publisher, store)) {
            var document = second.open(KEY);
            assertTrue(document.snapshot().uncertain());
            assertEquals(
                    SaveResult.UNCERTAIN,
                    document.saveCopy(document.snapshot().revision(), destination, true));
            assertEquals(SaveResult.SAVED, document.reconcilePublication());
            assertEquals(1, publisher.copies);
            assertTrue(document.snapshot().dirty());
        }
    }

    @Test
    void identifiedMovePreservesDocumentAndDraft() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        try (var session = session(vfs, new Publisher(vfs))) {
            var document = session.open(KEY);
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            vfs.path = Path.of("renamed.pbs");
            vfs.revision++;
            sessionBarrier(session);
            var destination = new DocumentKey("project", vfs.path);
            assertEquals(destination, document.snapshot().key());
            assertSame(document, session.open(destination));
            assertEquals("draft\n", document.snapshot().text());
            assertTrue(document.snapshot().dirty());
        }
    }

    @Test
    void barrierRejectsDegradedAndFailedScansWithoutClosingDraft() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        try (var session = session(vfs, new Publisher(vfs))) {
            var document = session.open(KEY);
            vfs.update("changed\n");
            sessionBarrier(session);
            assertEquals("changed\n", document.snapshot().text());
            assertTrue(document.replace(document.snapshot().revision(), "draft\n"));
            vfs.degraded = true;
            assertThrows(ExecutionException.class, () -> sessionBarrier(session));
            assertFalse(document.snapshot().closed());
            assertEquals("draft\n", document.snapshot().text());
            vfs.degraded = false;
            vfs.failRefresh = true;
            assertThrows(ExecutionException.class, () -> sessionBarrier(session));
            assertFalse(document.snapshot().closed());
        }
    }

    @Test
    void closingSessionTerminatesBarrierBlockedInScan() throws Exception {
        var vfs = new MemoryVfs("original\n".getBytes(StandardCharsets.UTF_8));
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        vfs.refreshAction =
                () -> {
                    started.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                    }
                };
        var session = session(vfs, new Publisher(vfs));
        try {
            var barrier = session.reconcileAll();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            session.close();
            assertThrows(ExecutionException.class, () -> barrier.get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            session.close();
        }
    }

    private static DefaultDocumentSession session(MemoryVfs vfs, DocumentPublisher publisher) {
        return session(vfs, publisher, new MemoryDrafts());
    }

    private static DefaultDocumentSession session(
            MemoryVfs vfs, DocumentPublisher publisher, DraftStore store) {
        return new DefaultDocumentSession(
                Map.of("project", new DocumentOrigin(vfs, false, publisher, ignored -> {})), store);
    }
}
