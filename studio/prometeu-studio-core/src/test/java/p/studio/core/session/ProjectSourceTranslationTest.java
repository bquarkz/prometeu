package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;
import p.vfs.impl.LocalVfs;

final class ProjectSourceTranslationTest {
    @TempDir Path temporary;

    @Test
    void solutionMustRemainAdmittedAndInstalledSourcesStayReadOnly() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.writeString(root.resolve("main.pbs"), "source");
        var recovery = new TransactionalRecoveryStore(temporary.toRealPath().resolve("recovery"));
        var files = new ProjectSourceFileReader(root);
        var admitted = new AtomicBoolean(true);
        ProjectSourceReader reader =
                (request, cancelled) ->
                        admitted.get()
                                ? files.read("main.pbs", "pbs", cancelled)
                                : new ProjectSourceReader.Problem(
                                        ProjectSourceReader.Issue.NOT_ADMITTED);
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
            adapter.configureSourceReader(reader);
            var solution = new ProjectSourceReader.SolutionSource("opaque-id");
            var preview =
                    assertInstanceOf(
                            ProjectDocuments.DeletePreview.class,
                            adapter.prepareDelete(solution, () -> false));
            admitted.set(false);
            assertFalse(adapter.delete(preview, () -> false).success());
            assertTrue(Files.exists(root.resolve("main.pbs")));
            assertInstanceOf(
                    ProjectDocuments.DeleteProblem.class,
                    adapter.prepareDelete(
                            new ProjectSourceReader.InstalledSource("sdk"), () -> false));
        }
    }
}
