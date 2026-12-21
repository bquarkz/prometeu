package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectSourceReader;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.api.DocumentKey;
import p.studio.document.api.DocumentOrigin;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.FileDraftStore;
import p.vfs.impl.LocalVfs;

final class ProjectDocumentHandoffTest {
    @TempDir Path temporary;

    @Test
    void conversionNeedsExplicitApprovalBeforeHandoff() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        Files.writeString(root.resolve("main.pbs"), "first\r\n");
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
                                new FileDraftStore(temporary.toRealPath().resolve("recovery")))) {
            var adapter = new ProjectDocumentAdapter(session, () -> () -> {}, null);
            var source = (ProjectSourceReader.Snapshot) files.read("main.pbs", "pbs", () -> false);
            var document = session.open(new DocumentKey("project", Path.of("main.pbs")));
            var binding = adapter.open(new ProjectDocumentAdmission(adapter, source, document));
            binding.replace(0, 0, 5, "second");
            var confirmation = new AtomicReference<CompletableFuture<Boolean>>();
            adapter.setHandoffConversionConfirmation(paths -> {
                assertEquals(List.of("main.pbs"), paths);
                var result = new CompletableFuture<Boolean>();
                confirmation.set(result);
                return result;
            });
            var handoff = adapter.handoff();
            var denied = handoff.saveAll().toCompletableFuture();
            assertFalse(denied.isDone());
            confirmation.get().complete(false);
            assertThrows(CompletionException.class, denied::join);
            assertEquals("first\r\n", Files.readString(root.resolve("main.pbs")));
            var approved = handoff.saveAll().toCompletableFuture();
            confirmation.get().complete(true);
            approved.join();
            assertEquals("second\n", Files.readString(root.resolve("main.pbs")));
        }
    }
}
