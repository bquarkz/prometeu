package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.session.ProjectDocuments;

final class ProjectDocumentSessionFactoryTest {
    @TempDir Path temporary;

    @Test
    void isolatedCompositionProvidesRecoveryAndHandoff() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var storage =
                Files.createDirectory(
                        temporary.toRealPath().resolve("private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        var oldState = Files.writeString(root.resolve(".studio"), "old recovery data");
        try (var owned = ProjectDocumentSessionFactory.open(root, storage, "pbs", Map.of(), null)) {
            var adapter = owned.adapter(() -> () -> {}, null);
            assertTrue(adapter.recovery().isPresent());
            var draft = adapter.createDraft();
            assertEquals(
                    ProjectDocuments.SaveStatus.DESTINATION_REQUIRED,
                    draft.save(draft.snapshot().revision(), () -> false).status());
            assertTrue(adapter.handoff().hasUnsavedChanges().toCompletableFuture().join());
        }
        assertEquals("old recovery data", Files.readString(oldState));
    }
}
