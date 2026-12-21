package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader.FileEntry;
import p.studio.api.project.ProjectSourceReader.Snapshot;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.api.DocumentPublisher;
import p.studio.document.api.Publication;
import p.studio.document.api.PublicationJournal;
import p.studio.document.api.PublicationStatus;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;
import p.vfs.api.VfsEntry;
import p.vfs.impl.LocalVfs;

final class ProjectDraftPublicationTest {
    @TempDir Path temporary;

    @Test
    void firstSaveBindsSameEditorAndUpdatesDurableTab() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var recovery = new TransactionalRecoveryStore(temporary.toRealPath().resolve("recovery"));
        var files = new ProjectSourceFileReader(root);
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectDocumentPublisher(vfs, files, "pbs"),
                                                path -> {})),
                                new TransactionalDraftStore(recovery))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            adapter.configureDraftPublication(recovery, files, "pbs");
            var editor = adapter.createDraft();
            var initial = editor.snapshot();
            assertNull(initial.path());
            assertEquals(
                    ProjectDocuments.SaveStatus.DESTINATION_REQUIRED,
                    editor.save(initial.revision(), () -> false).status());
            var edited = editor.replace(initial.revision(), 0, 0, "hello");
            var layout =
                    new ProjectDocumentRecovery.Layout(
                            List.of(
                                    new ProjectDocumentRecovery.Tab(
                                            initial.id(),
                                            null,
                                            edited.revision(),
                                            false,
                                            0,
                                            0,
                                            0,
                                            0)),
                            initial.id());
            recovery.discard(RecoveryLayoutCodec.encodeLayout(layout), Map.of());
            var result = editor.saveAs(edited.revision(), "first.pbs", () -> false);
            assertEquals(ProjectDocuments.SaveStatus.SAVED, result.status());
            assertEquals("hello", Files.readString(root.resolve("first.pbs")));
            assertEquals(initial.id(), editor.snapshot().id());
            assertEquals("first.pbs", editor.snapshot().path());
            assertEquals(
                    "first.pbs",
                    RecoveryLayoutCodec.decodeLayout(recovery.layout())
                            .tabs()
                            .getFirst()
                            .source()
                            .value());
        }
    }

    @Test
    void boundSaveAsRebindsAndRetainsEditMadeDuringCopy() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("bound-project"));
        Files.writeString(root.resolve("original.pbs"), "source");
        var recovery =
                new TransactionalRecoveryStore(temporary.toRealPath().resolve("bound-recovery"));
        var files = new ProjectSourceFileReader(root);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        String editorId;
        try (var vfs = LocalVfs.open(root)) {
            var actual = new ProjectDocumentPublisher(vfs, files, "pbs");
            var publisher =
                    new DocumentPublisher() {
                        public byte[] prepare(
                                DocumentKey key, VfsEntry expected, byte[] base, byte[] bytes)
                                throws IOException {
                            return actual.prepare(key, expected, base, bytes);
                        }

                        public Publication publish(
                                DocumentKey key,
                                VfsEntry expected,
                                byte[] base,
                                byte[] bytes,
                                byte[] token,
                                PublicationJournal journal)
                                throws IOException {
                            return actual.publish(key, expected, base, bytes, token, journal);
                        }

                        public Publication reconcile(DocumentKey key, byte[] token) {
                            return actual.reconcile(key, token);
                        }

                        public byte[] prepareCopy(
                                DocumentKey source, DocumentKey destination, byte[] bytes) {
                            return actual.prepareCopy(source, destination, bytes);
                        }

                        public Publication copy(
                                DocumentKey source,
                                DocumentKey destination,
                                byte[] bytes,
                                byte[] token,
                                PublicationJournal journal)
                                throws IOException {
                            var result = actual.copy(source, destination, bytes, token, journal);
                            entered.countDown();
                            try {
                                if (!release.await(5, TimeUnit.SECONDS))
                                    throw new IOException("timeout");
                            } catch (InterruptedException error) {
                                throw new IOException(error);
                            }
                            return result;
                        }

                        public Optional<String> verifiedCopyIdentity(
                                DocumentKey source, DocumentKey destination, byte[] token) {
                            return actual.verifiedCopyIdentity(source, destination, token);
                        }

                        public void forgetCopy(
                                DocumentKey source, DocumentKey destination, byte[] token) {
                            actual.forgetCopy(source, destination, token);
                        }
                    };
            try (var session =
                            new DefaultDocumentSession(
                                    Map.of(
                                            "project",
                                            new DocumentOrigin(vfs, false, publisher, path -> {})),
                                    new TransactionalDraftStore(recovery));
                    var worker = Executors.newSingleThreadExecutor()) {
                var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
                adapter.configureDraftPublication(recovery, files, "pbs");
                var request = new FileEntry("original.pbs");
                var observed = (Snapshot) files.read("original.pbs", "pbs", () -> false);
                var editor =
                        adapter.open(
                                (ProjectDocuments.Prepared)
                                        adapter.prepare(request, observed, () -> false));
                var edited = editor.replace(0, 0, 6, "draft");
                editorId = edited.id();
                var tab =
                        new ProjectDocumentRecovery.Tab(
                                editorId,
                                new CodeDocumentRef(
                                        ProjectLocalStudioState.CodeDocumentRef.Kind.FILE,
                                        "original.pbs"),
                                edited.revision(),
                                false,
                                0,
                                0,
                                0,
                                0);
                var journal = adapter.recovery().orElseThrow();
                assertEquals(
                        ProjectDocumentRecovery.State.DURABLE,
                        journal.publish(
                                        journal.capture(
                                                new ProjectDocumentRecovery.Layout(
                                                        List.of(tab), editorId)))
                                .state());
                var copy =
                        worker.submit(
                                () -> editor.saveAs(edited.revision(), "copy.pbs", () -> false));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                editor.replace(edited.revision(), 5, 5, " later");
                release.countDown();
                var result = copy.get(5, TimeUnit.SECONDS);
                assertEquals(ProjectDocuments.SaveStatus.SAVED, result.status());
                assertEquals("source", Files.readString(root.resolve("original.pbs")));
                assertEquals("draft", Files.readString(root.resolve("copy.pbs")));
                assertEquals("copy.pbs", editor.snapshot().path());
                assertEquals("draft later", editor.snapshot().text());
                assertTrue(editor.snapshot().dirty());
            } finally {
                release.countDown();
            }
        }
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectDocumentPublisher(vfs, files, "pbs"),
                                                path -> {})),
                                new TransactionalDraftStore(recovery))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            adapter.configureDraftPublication(recovery, files, "pbs");
            var restored = adapter.recovery().orElseThrow().restore().editors().get(editorId);
            assertNotNull(restored);
            assertEquals("copy.pbs", restored.snapshot().path());
            assertEquals("draft later", restored.snapshot().text());
        }
    }

    @Test
    void uncertainBoundCopyReconcilesOriginalDestinationWithoutRepublishing() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("uncertain-project"));
        Files.writeString(root.resolve("original.pbs"), "source");
        var recovery =
                new TransactionalRecoveryStore(
                        temporary.toRealPath().resolve("uncertain-recovery"));
        var files = new ProjectSourceFileReader(root);
        var copies = new AtomicInteger();
        var reconciliations = new AtomicInteger();
        try (var vfs = LocalVfs.open(root)) {
            var actual = new ProjectDocumentPublisher(vfs, files, "pbs");
            var publisher =
                    (DocumentPublisher)
                            Proxy.newProxyInstance(
                                    DocumentPublisher.class.getClassLoader(),
                                    new Class<?>[] {DocumentPublisher.class},
                                    (proxy, method, args) -> {
                                        if (method.getName().equals("copy")) {
                                            copies.incrementAndGet();
                                            try {
                                                method.invoke(actual, args);
                                            } catch (InvocationTargetException failure) {
                                                throw failure.getCause();
                                            }
                                            return new Publication(PublicationStatus.UNCERTAIN);
                                        }
                                        if (method.getName().equals("reconcileCopy")
                                                && reconciliations.incrementAndGet() == 1)
                                            return new Publication(PublicationStatus.UNCERTAIN);
                                        try {
                                            return method.invoke(actual, args);
                                        } catch (InvocationTargetException failure) {
                                            throw failure.getCause();
                                        }
                                    });
            try (var session =
                    new DefaultDocumentSession(
                            Map.of(
                                    "project",
                                    new DocumentOrigin(vfs, false, publisher, path -> {})),
                            new TransactionalDraftStore(recovery))) {
                var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
                adapter.configureDraftPublication(recovery, files, "pbs");
                var request = new FileEntry("original.pbs");
                var observed = (Snapshot) files.read("original.pbs", "pbs", () -> false);
                var editor =
                        adapter.open(
                                (ProjectDocuments.Prepared)
                                        adapter.prepare(request, observed, () -> false));
                var edited = editor.replace(0, 0, 6, "draft");
                var tab =
                        new ProjectDocumentRecovery.Tab(
                                edited.id(),
                                new CodeDocumentRef(
                                        ProjectLocalStudioState.CodeDocumentRef.Kind.FILE,
                                        "original.pbs"),
                                edited.revision(),
                                false,
                                0,
                                0,
                                0,
                                0);
                var journal = adapter.recovery().orElseThrow();
                assertEquals(
                        ProjectDocumentRecovery.State.DURABLE,
                        journal.publish(
                                        journal.capture(
                                                new ProjectDocumentRecovery.Layout(
                                                        List.of(tab), edited.id())))
                                .state());
                assertEquals(
                        ProjectDocuments.SaveStatus.UNCERTAIN,
                        editor.saveAs(edited.revision(), "copy.pbs", () -> false).status());
                assertEquals(Optional.of("copy.pbs"), editor.pendingDestination());
                assertEquals(
                        ProjectDocuments.SaveStatus.SAVED,
                        editor.saveAs(edited.revision(), "copy.pbs", () -> false).status());
                assertEquals(1, copies.get());
                assertEquals("copy.pbs", editor.snapshot().path());
                assertEquals("draft", Files.readString(root.resolve("copy.pbs")));
            }
        }
    }

    @Test
    void boundCopyRejectsExternalChangeAfterDecision() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("changed-project"));
        Files.writeString(root.resolve("original.pbs"), "source");
        var recovery =
                new TransactionalRecoveryStore(temporary.toRealPath().resolve("changed-recovery"));
        var files = new ProjectSourceFileReader(root);
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "project",
                                        new DocumentOrigin(
                                                vfs,
                                                false,
                                                new ProjectDocumentPublisher(vfs, files, "pbs"),
                                                path -> {})),
                                new TransactionalDraftStore(recovery))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            adapter.configureDraftPublication(recovery, files, "pbs");
            var request = new FileEntry("original.pbs");
            var observed = (Snapshot) files.read("original.pbs", "pbs", () -> false);
            var editor =
                    adapter.open(
                            (ProjectDocuments.Prepared)
                                    adapter.prepare(request, observed, () -> false));
            var edited = editor.replace(0, 0, 6, "draft");
            var tab =
                    new ProjectDocumentRecovery.Tab(
                            edited.id(),
                            new CodeDocumentRef(
                                    ProjectLocalStudioState.CodeDocumentRef.Kind.FILE,
                                    "original.pbs"),
                            edited.revision(),
                            false,
                            0,
                            0,
                            0,
                            0);
            var journal = adapter.recovery().orElseThrow();
            assertEquals(
                    ProjectDocumentRecovery.State.DURABLE,
                    journal.publish(
                                    journal.capture(
                                            new ProjectDocumentRecovery.Layout(
                                                    List.of(tab), edited.id())))
                            .state());
            Files.writeString(root.resolve("original.pbs"), "external change");
            var status = editor.saveAs(edited.revision(), "copy.pbs", () -> false).status();
            assertTrue(
                    status == ProjectDocuments.SaveStatus.CONFLICT
                            || status == ProjectDocuments.SaveStatus.STALE);
            assertFalse(Files.exists(root.resolve("copy.pbs")));
            assertEquals("draft", editor.snapshot().text());
            assertEquals("external change", Files.readString(root.resolve("original.pbs")));
        }
    }
}
