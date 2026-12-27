package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import p.studio.api.session.ProjectDocuments;

final class ProjectDocumentSessionFactoryTest {
    @TempDir Path temporary;

    @ParameterizedTest
    @ValueSource(strings = {".studio", ".Studio"})
    void isolatedCompositionProvidesRecoveryAndHandoff(String stateName) throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var storage =
                Files.createDirectory(
                        temporary.toRealPath().resolve("private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        var oldState = Files.writeString(root.resolve(stateName), "old recovery data");
        try (var owned = ProjectDocumentSessionFactory.open(root, storage, "pbs", Map.of(), null)) {
            assertFalse(owned.filesystem().snapshot().entries().containsKey(Path.of(stateName)));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> owned.filesystem().read(Path.of(stateName)));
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
