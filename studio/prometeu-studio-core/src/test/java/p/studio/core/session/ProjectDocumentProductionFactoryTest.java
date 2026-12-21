package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.api.automation.AutomationConnectionLifecycle;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectDocumentStorageException;
import p.studio.api.session.ProjectTextChange;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.support.ControlledOperations;

final class ProjectDocumentProductionFactoryTest {
    @TempDir Path temporary;

    @Test
    void configuredFactoryOwnsDocumentAuthorityForSessionLifetime() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("project"));
        var storage =
                Files.createDirectory(
                        temporary.toRealPath().resolve("private"),
                        PosixFilePermissions.asFileAttribute(
                                PosixFilePermissions.fromString("rwx------")));
        var mapper = new ObjectMapper();
        var lifecycle =
                new LspLifecyclePort() {
                    public void boot(ProjectReference project) {}

                    public void shutdown(ProjectReference project) {}
                };
        try (var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        new ProjectLocalStudioSetupStore(mapper),
                        lifecycle,
                        new ProjectAccessRegistry(),
                        new ControlledOperations(),
                        AutomationConnectionLifecycle.none(),
                        AgentIntegrationPreparation.unavailable(),
                        project -> Optional.empty(),
                        project -> Optional.empty(),
                        project ->
                                Optional.of((request, cancelled) ->
                                        new ProjectSourceReader.Problem(
                                                ProjectSourceReader.Issue.NOT_ADMITTED)))) {
            factory.setDocumentStorage(storage);
            var project = new ProjectReference("test", "1.0.0", "pbs", 1, ProjectTarget.Game, root);
            var session = factory.open(project);
            var documents = session.documents().orElseThrow();
            assertInstanceOf(ProjectDocumentAdapter.class, documents);
            var editor = documents.createDraft();
            assertNull(editor.snapshot().path());
            var changes = new ArrayList<ProjectTextChange>();
            var observation = editor.observeTextChanges(changes::add).orElseThrow();
            var initial = observation.snapshot();
            var edited = editor.replace(initial.revision(), 0, initial.text().length(), "😀\r\n");
            assertEquals("😀\n", edited.text());
            assertEquals(1, changes.size());
            assertEquals(initial.binding(), changes.get(0).binding());
            assertEquals(initial.revision(), changes.get(0).previousRevision());
            assertEquals(edited.revision(), changes.get(0).revision());
            assertEquals("😀\n", changes.get(0).insertedText());
            observation.unsubscribe().run();
            session.close();
            assertFalse(editor.snapshot().available());
        }
    }

    @Test
    void unsupportedWindowsDoesNotFallBackToLegacyDocuments() throws Exception {
        var root = Files.createDirectory(temporary.toRealPath().resolve("windows-project"));
        var storage = Files.createDirectory(temporary.toRealPath().resolve("windows-private"));
        var mapper = new ObjectMapper();
        var lifecycle =
                new LspLifecyclePort() {
                    public void boot(ProjectReference project) {}

                    public void shutdown(ProjectReference project) {}
                };
        try (var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        new ProjectLocalStudioSetupStore(mapper),
                        lifecycle,
                        new ProjectAccessRegistry(),
                        new ControlledOperations(),
                        AutomationConnectionLifecycle.none(),
                        AgentIntegrationPreparation.unavailable(),
                        project -> Optional.empty(),
                        project -> Optional.empty(),
                        project ->
                                Optional.of((request, cancelled) ->
                                        new ProjectSourceReader.Problem(
                                                ProjectSourceReader.Issue.NOT_ADMITTED)))) {
            factory.setDocumentStorage(storage);
            var project = new ProjectReference("test", "1.0.0", "pbs", 1, ProjectTarget.Game, root);
            var previous = System.getProperty("os.name");
            try {
                System.setProperty("os.name", "Windows 11");
                var failure =
                        assertThrows(
                                ProjectDocumentStorageException.class, () -> factory.open(project));
                assertTrue(failure.unsupportedPlatform());
            } finally {
                if (previous == null) System.clearProperty("os.name");
                else System.setProperty("os.name", previous);
            }
        }
    }
}
