package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ResourceEditContext;
import p.studio.api.session.ResourceEditDescription;
import p.studio.core.project.ProjectSourceFileReader;
import p.studio.document.impl.DefaultDocumentSession;
import p.studio.document.impl.TransactionalDraftStore;
import p.studio.document.impl.TransactionalRecoveryStore;

class ProjectFileCreationTest {
    @TempDir Path temp;

    @Test
    void createsAndBlocksWhileAnEarlierIntentIsUnresolved() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var session = new DefaultDocumentSession(Map.of(), new TransactionalDraftStore(store));
        var creation = new ProjectFileCreation(session, store, new ProjectSourceFileReader(root));
        var result = creation.create("first.pbs", "hello", () -> false);
        assertEquals(ProjectDocuments.SaveStatus.SAVED, result.status());
        assertEquals("hello", Files.readString(root.resolve("first.pbs")));
        assertTrue(store.fileIntents().isEmpty());
        var undo = result.undo().orElseThrow();
        Files.writeString(root.resolve("first.pbs"), "changed");
        assertEquals(
                ProjectDocuments.SaveStatus.CONFLICT,
                creation.undo(undo, () -> true, () -> false).status());
        assertEquals("changed", Files.readString(root.resolve("first.pbs")));
        var second = creation.create("third.pbs", "third", () -> false);
        assertEquals(
                ProjectDocuments.SaveStatus.BUSY,
                creation.undo(second.undo().orElseThrow(), () -> false, () -> false).status());
        assertEquals(
                ProjectDocuments.SaveStatus.SAVED,
                creation.undo(second.undo().orElseThrow(), () -> true, () -> false).status());
        assertFalse(Files.exists(root.resolve("third.pbs")));
        store.beginFileIntent(new byte[] {1});
        assertEquals(
                ProjectDocuments.SaveStatus.UNCERTAIN,
                creation.create("second.pbs", "other", () -> false).status());
        assertFalse(Files.exists(root.resolve("second.pbs")));
    }

    @Test
    void reviewRequiresTheObservedStateToRemainCurrent() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var session = new DefaultDocumentSession(Map.of(), new TransactionalDraftStore(store));
        var creation = new ProjectFileCreation(session, store, new ProjectSourceFileReader(root));
        store.beginExclusiveFileIntent("create\nreview.pbs".getBytes(StandardCharsets.UTF_8));
        var missing = creation.review(() -> false).getFirst();
        assertTrue(missing.current().isEmpty());
        Files.writeString(root.resolve("review.pbs"), "external");
        assertFalse(creation.resolve(missing, () -> false));
        var present = creation.review(() -> false).getFirst();
        assertEquals("external", present.current().orElseThrow().text());
        assertTrue(creation.resolve(present, () -> false));
        assertTrue(store.fileIntents().isEmpty());
        assertEquals("external", Files.readString(root.resolve("review.pbs")));
    }

    @Test
    void resourceIntentReviewExposesPathsWithoutClaimingFilesystemObservation() throws Exception {
        var root = Files.createDirectory(temp.toRealPath().resolve("project"));
        var store = new TransactionalRecoveryStore(temp.toRealPath().resolve("recovery"));
        var session = new DefaultDocumentSession(Map.of(), new TransactionalDraftStore(store));
        var creation = new ProjectFileCreation(session, store, new ProjectSourceFileReader(root));
        var id = store.nextResourceIntentId();
        var description =
                new ResourceEditDescription(
                        new ResourceEditContext("Move bank", List.of("assets/old", "assets/new")),
                        List.of("src/main.pbs"));
        assertThrows(
                IOException.class,
                () ->
                        store.publishResourceIntent(
                                id,
                                description.encode(),
                                Map.of(),
                                () -> {
                                    throw new IOException("Uncertain resource publication");
                                },
                                () -> true));
        var review = creation.review(() -> false).getFirst();
        assertEquals("resource-prepared", review.operation());
        assertEquals(id, review.transactionId().orElseThrow());
        assertEquals(List.of("assets/old", "assets/new"), review.resourcePaths());
        assertEquals(List.of("src/main.pbs"), review.sourcePaths());
        assertTrue(review.current().isEmpty());
        assertFalse(creation.resolve(review, () -> false));
        assertEquals(1, store.fileIntents().size());
    }
}
