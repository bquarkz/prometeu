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
import p.studio.api.session.ProjectDocumentRecovery;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;
import p.vfs.impl.LocalVfs;

final class ProjectClosedMoveReviewTest {
    @TempDir Path temporary;

    @Test
    void reviewedCompletedMoveUpdatesLayoutWithoutOpeningEditorOrRepeatingMove() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var source = Files.writeString(root.resolve("source.pbs"), "source");
        var recovery = new TransactionalRecoveryStore(temporary.toRealPath().resolve("recovery"));
        var layout =
                new ProjectDocumentRecovery.Layout(
                        List.of(
                                new ProjectDocumentRecovery.Tab(
                                        "tab",
                                        new CodeDocumentRef(
                                                CodeDocumentRef.Kind.FILE, "source.pbs"),
                                        0,
                                        false,
                                        0,
                                        0,
                                        0,
                                        0)),
                        "tab");
        recovery.discard(RecoveryLayoutCodec.encodeLayout(layout), Map.of());
        var encoder = Base64.getEncoder();
        var data =
                ("move\n"
                                + encoder.encodeToString(
                                        "source.pbs".getBytes(StandardCharsets.UTF_8))
                                + "\n"
                                + encoder.encodeToString(
                                        "destination.pbs".getBytes(StandardCharsets.UTF_8)))
                        .getBytes(StandardCharsets.UTF_8);
        recovery.beginExclusiveFileIntent(data);
        Files.move(source, root.resolve("destination.pbs"));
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
            var review = adapter.reviewFileIntents(() -> false).getFirst();
            assertTrue(review.current().isEmpty());
            assertEquals("source", review.destinationCurrent().orElseThrow().text());
            assertTrue(adapter.resolveFileRelocation(review, () -> false).success());
            assertTrue(recovery.fileIntents().isEmpty());
            assertEquals(
                    "destination.pbs",
                    RecoveryLayoutCodec.decodeLayout(recovery.layout())
                            .tabs()
                            .getFirst()
                            .source()
                            .value());
            assertFalse(Files.exists(source));
            assertEquals("source", Files.readString(root.resolve("destination.pbs")));
        }
    }
}
