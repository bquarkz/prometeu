package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.api.session.ProjectDocuments;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;
import p.vfs.impl.LocalVfs;

final class ProjectReviewedMoveTest {
    @TempDir Path temporary;

    @Test
    void humanReviewAdoptsAlreadyMovedFileWithoutRepeatingMove() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.writeString(root.resolve("before.pbs"), "source");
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
            var request = new ProjectSourceReader.FileEntry("before.pbs");
            var source =
                    (ProjectSourceReader.Snapshot) files.read("before.pbs", "pbs", () -> false);
            var binding =
                    (ProjectDocumentBinding)
                            adapter.open(
                                    (ProjectDocuments.Prepared)
                                            adapter.prepare(request, source, () -> false));
            var state = binding.snapshot();
            var tab =
                    new ProjectDocumentRecovery.Tab(
                            state.id(),
                            new CodeDocumentRef(CodeDocumentRef.Kind.FILE, "before.pbs"),
                            state.revision(),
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
                                                    List.of(tab), state.id())))
                            .state());
            session.beginRelocation(binding.textDocument());
            var encoder = Base64.getEncoder();
            var intent =
                    "move\n"
                            + encoder.encodeToString("before.pbs".getBytes(StandardCharsets.UTF_8))
                            + "\n"
                            + encoder.encodeToString("after.pbs".getBytes(StandardCharsets.UTF_8));
            recovery.beginExclusiveFileIntent(intent.getBytes(StandardCharsets.UTF_8));
            Files.move(root.resolve("before.pbs"), root.resolve("after.pbs"));
            var review = adapter.reviewFileIntents(() -> false).getFirst();
            var result = adapter.resolveFileRelocation(review, () -> false);
            assertEquals(ProjectDocuments.SaveStatus.SAVED, result.status());
            assertEquals("after.pbs", binding.snapshot().path());
            assertFalse(binding.textDocument().snapshot().uncertain());
            assertTrue(recovery.fileIntents().isEmpty());
            assertEquals("source", Files.readString(root.resolve("after.pbs")));
            assertFalse(Files.exists(root.resolve("before.pbs")));
        }
    }
}
