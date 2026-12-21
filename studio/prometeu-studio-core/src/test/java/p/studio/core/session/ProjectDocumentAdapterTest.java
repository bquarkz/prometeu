package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments.Prepared;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.api.DocumentSnapshot;
import p.studio.document.api.DocumentSubscription;
import p.studio.document.api.TextDocument;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.FileDraftStore;
import p.vfs.api.Vfs;
import p.vfs.impl.LocalVfs;

final class ProjectDocumentAdapterTest {
    @Test
    void openingSameDocumentReusesBindingAndClosingRetiresIt() {
        var adapter = new ProjectDocumentAdapter(null, () -> () -> {}, null);
        var source =
                new ProjectSourceReader.Snapshot(
                        "source",
                        "main.pbs",
                        ProjectSourceReader.Origin.PROJECT,
                        "pbs",
                        "",
                        new ProjectSourceReader.Format(
                                false, ProjectSourceReader.LineEndings.LF, false, "", 0));
        var document = document(new AtomicBoolean());
        var admission = new ProjectDocumentAdmission(adapter, source, document);
        var first = adapter.open(admission);
        assertSame(first, adapter.open(admission));
        assertTrue(first.close(0, false));
        assertThrows(IllegalStateException.class, () -> adapter.open(admission));
        var reopened =
                adapter.open(
                        new ProjectDocumentAdmission(
                                adapter, source, document(new AtomicBoolean())));
        assertNotSame(first, reopened);
    }

    private static TextDocument document(AtomicBoolean closed) {
        return (TextDocument)
                Proxy.newProxyInstance(
                        TextDocument.class.getClassLoader(),
                        new Class<?>[] {TextDocument.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "snapshot" ->
                                            new DocumentSnapshot(
                                                    new DocumentKey("project", Path.of("main.pbs")),
                                                    "",
                                                    0,
                                                    false,
                                                    false,
                                                    false,
                                                    false,
                                                    null,
                                                    false,
                                                    false,
                                                    closed.get(),
                                                    null,
                                                    "");
                                    case "observe" -> (DocumentSubscription) () -> {};
                                    case "close" -> {
                                        closed.set(true);
                                        yield null;
                                    }
                                    default ->
                                            throw new UnsupportedOperationException(
                                                    method.getName());
                                });
    }

    @Test
    void abandonedAdmissionsReleaseOnlyWhenNoOtherAdmissionOrEditorOwnsDocument(
            @TempDir Path temporary) throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("sdk"));
        Files.writeString(root.resolve("library.pbs"), "source");
        var released = new AtomicInteger();
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "installed",
                                        new DocumentOrigin(
                                                vfs,
                                                true,
                                                null,
                                                path -> released.incrementAndGet())),
                                new FileDraftStore(temporary.toRealPath().resolve("drafts")))) {
            var installed =
                    new InstalledDocumentOrigins() {
                        public Vfs installedDocumentVfs() {
                            return vfs;
                        }

                        public Path registerInstalledDocument(String sourceId) {
                            return Path.of("library.pbs");
                        }

                        public void releaseInstalledDocument(Path path) {
                            released.incrementAndGet();
                        }
                    };
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, installed);
            var source =
                    new ProjectSourceReader.Snapshot(
                            "sdk",
                            "library.pbs",
                            ProjectSourceReader.Origin.SDK,
                            "pbs",
                            "source",
                            new ProjectSourceReader.Format(
                                    false, ProjectSourceReader.LineEndings.NONE, false, "", 6));
            var request = new ProjectSourceReader.InstalledSource("sdk");
            var first = (Prepared) adapter.prepare(request, source, () -> false);
            var second = (Prepared) adapter.prepare(request, source, () -> false);
            first.close();
            assertEquals(0, released.get());
            var editor = adapter.open(second);
            second.close();
            assertEquals(0, released.get());
            assertTrue(editor.snapshot().available());
            assertTrue(editor.close(editor.snapshot().revision(), false));
            assertEquals(1, released.get());
        }
    }

    @Test
    void missingInstalledSourceStaysOpenAndReportsUnavailable(@TempDir Path temporary)
            throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("sdk"));
        Files.writeString(root.resolve("library.pbs"), "source");
        try (var vfs = LocalVfs.open(root);
                var session =
                        new DefaultDocumentSession(
                                Map.of(
                                        "installed",
                                        new DocumentOrigin(vfs, true, null, path -> {})),
                                new FileDraftStore(temporary.toRealPath().resolve("drafts")))) {
            var installed =
                    new InstalledDocumentOrigins() {
                        public Vfs installedDocumentVfs() {
                            return vfs;
                        }

                        public Path registerInstalledDocument(String sourceId) {
                            return Path.of("library.pbs");
                        }

                        public void releaseInstalledDocument(Path path) {}
                    };
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, installed);
            var source =
                    new ProjectSourceReader.Snapshot(
                            "sdk",
                            "library.pbs",
                            ProjectSourceReader.Origin.SDK,
                            "pbs",
                            "source",
                            new ProjectSourceReader.Format(
                                    false, ProjectSourceReader.LineEndings.NONE, false, "", 6));
            var prepared =
                    (Prepared)
                            adapter.prepare(
                                    new ProjectSourceReader.InstalledSource("sdk"),
                                    source,
                                    () -> false);
            var editor = adapter.open(prepared);
            Files.delete(root.resolve("library.pbs"));
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!editor.sourceUnavailable() && System.nanoTime() < deadline) {
                session.reconcileAll().handle((value, error) -> null).join();
                if (!editor.sourceUnavailable()) Thread.sleep(10);
            }
            assertTrue(editor.sourceUnavailable());
            assertTrue(editor.snapshot().available());
            assertEquals("source", editor.snapshot().text());
        }
    }
}
