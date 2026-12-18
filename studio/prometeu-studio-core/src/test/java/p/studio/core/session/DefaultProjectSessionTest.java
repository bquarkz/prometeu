package p.studio.core.session;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.api.automation.AutomationConnectionLifecycle;
import p.studio.api.automation.AutomationException;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectLocalStudioSetup.AgentIntegrationSetup;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef.Kind;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectLocalStudioState.CodeEditorState;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSolution;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectLanguageService.ViewPresentation;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.support.ControlledOperations;

final class DefaultProjectSessionTest {
    @TempDir Path temporaryDirectory;

    @Test
    void projectListsArenaFilesBeforeReadingTheirGameObjects() throws Exception {
        var mapper = new ObjectMapper();
        try (var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        new ProjectLocalStudioSetupStore(mapper),
                        new RecordingLsp(),
                        new ProjectAccessRegistry(),
                        new ControlledOperations())) {
            var session = factory.openForPlay(project());
            assertTrue(session.listScenes().isEmpty());
            var directory = Files.createDirectory(temporaryDirectory.resolve("scenes"));
            var file = directory.resolve("Workshop.json");
            Files.writeString(
                    file,
                    """
                    {"gameObjects":[{"id":"a","name":"Root","children":[{"id":"a","name":"Child"}]}]}
                    """);
            var arena = session.listScenes().getFirst();
            assertEquals("Workshop", arena.name());
            assertTrue(
                    assertThrows(IllegalArgumentException.class, arena::load)
                            .getMessage()
                            .contains("Duplicate"));
            Files.writeString(
                    file,
                    """
                    {"gameObjects":[{"id":"a","name":"Root","behaviours":["Sensor","Sensor"]}]}
                    """);
            assertThrows(IllegalArgumentException.class, arena::load);
            Files.writeString(
                    file,
                    """
                    {"gameObjects":[{"id":"a","name":"Sensor"},{"id":"b","name":"Sensor"}]}
                    """);
            assertEquals(
                    List.of("a", "b"), arena.load().stream().map(object -> object.id()).toList());
        }
    }

    @Test
    void factoryLoadsStateBootsLspAndCloseIsOrderedAndIdempotent() throws Exception {
        final var mapper = new ObjectMapper();
        final var stateStore = new ProjectLocalStudioStateStore(mapper);
        final var setupStore = new ProjectLocalStudioSetupStore(mapper);
        final var lsp = new RecordingLsp();
        final var access = new ProjectAccessRegistry();
        final var factory =
                new DefaultProjectSessionFactory(
                        stateStore, setupStore, lsp, access, new ControlledOperations());
        final var project = project();

        final var session = factory.open(project);
        assertTrue(session.sourceReader().isEmpty());
        var source = temporaryDirectory.resolve("diagnostic.pbs");
        Files.writeString(source, "fn x() {}\n");
        var origin = Map.<String, Object>of("uri", source.toUri().toString());
        var navigation = session.diagnosticSources();
        assertEquals("fn x() {}\n", navigation.read(origin).text());
        assertEquals(project.rootPath().toRealPath(), access.requireOpenRoot(project.rootPath()));
        final var next =
                ProjectLocalStudioState.defaults()
                        .withOpenShellState(new ProjectLocalStudioState.OpenShellState("DEBUG"));
        session.replaceProjectLocalStudioState(next);
        session.close();
        session.close();
        assertEquals("Project closed", navigation.read(origin).status());
        assertNull(navigation.read(origin).path());
        assertThrows(AutomationException.class, () -> access.requireOpenRoot(project.rootPath()));

        assertEquals(1, lsp.boots);
        assertEquals(1, lsp.shutdowns);
        assertEquals(next, stateStore.load(project));
    }

    @Test
    void closingProjectSessionsFlushesTheirLatestDocumentsAndFontScaleIndependently()
            throws Exception {
        final var mapper = new ObjectMapper();
        final var stateStore = new ProjectLocalStudioStateStore(mapper);
        final var firstProject = project();
        final var secondProject =
                new ProjectReference(
                        "Other",
                        "1",
                        "pbs",
                        1,
                        ProjectTarget.Game,
                        Files.createDirectory(temporaryDirectory.resolve("other")));
        final var firstInitial =
                ProjectLocalStudioState.defaults()
                        .withCodeLayout(
                                new ProjectLocalStudioState.CodeLayout(
                                        .24, .20, .58, .62, .68, .47))
                        .withCodeTreeState(
                                ProjectLocalStudioState.CodeTreeState.DEFAULT.withFiles(
                                        List.of("src")));
        final var secondInitial =
                ProjectLocalStudioState.defaults()
                        .withOpenShellState(new ProjectLocalStudioState.OpenShellState("ARENAS"))
                        .withCodeTreeState(
                                ProjectLocalStudioState.CodeTreeState.DEFAULT.withFiles(
                                        List.of("game")));
        stateStore.save(firstProject, firstInitial);
        stateStore.save(secondProject, secondInitial);

        final var file = new CodeDocumentRef(Kind.FILE, "src/main.pbs");
        final var installed = new CodeDocumentRef(Kind.INSTALLED, "core:module/source");
        final var solution = new CodeDocumentRef(Kind.SOLUTION, "solution:other-entry");
        final var firstDocuments = new CodeDocumentsState(List.of(installed, file), file);
        final var secondDocuments = new CodeDocumentsState(List.of(solution), solution);
        final var firstEditor = new CodeEditorState(1.45);
        final var secondEditor = new CodeEditorState(.75);

        try (var factory =
                new DefaultProjectSessionFactory(
                        stateStore,
                        new ProjectLocalStudioSetupStore(mapper),
                        new RecordingLsp(),
                        new ProjectAccessRegistry(),
                        new ControlledOperations())) {
            try (var first = factory.open(firstProject);
                    var second = factory.open(secondProject)) {
                first.replaceProjectLocalStudioState(
                        first.projectLocalStudioState()
                                .withCodeDocumentsState(firstDocuments)
                                .withCodeEditorState(firstEditor));
                second.replaceProjectLocalStudioState(
                        second.projectLocalStudioState()
                                .withCodeEditorState(secondEditor)
                                .withCodeDocumentsState(secondDocuments));
                assertEquals(firstInitial, stateStore.load(firstProject));
                first.close();
                final var firstSaved = stateStore.load(firstProject);
                assertEquals(firstDocuments, firstSaved.codeDocumentsState());
                assertEquals(firstEditor, firstSaved.codeEditorState());
                assertEquals(secondInitial, stateStore.load(secondProject));
            }
            try (var second = factory.open(secondProject);
                    var first = factory.open(firstProject)) {
                final var firstRestored = first.projectLocalStudioState();
                final var secondRestored = second.projectLocalStudioState();
                assertEquals(firstDocuments, firstRestored.codeDocumentsState());
                assertEquals(secondDocuments, secondRestored.codeDocumentsState());
                assertEquals(firstEditor, firstRestored.codeEditorState());
                assertEquals(secondEditor, secondRestored.codeEditorState());
                assertEquals(firstInitial.codeLayout(), firstRestored.codeLayout());
                assertEquals(firstInitial.codeTreeState(), firstRestored.codeTreeState());
                assertEquals(secondInitial.openShellState(), secondRestored.openShellState());
                assertEquals(secondInitial.codeTreeState(), secondRestored.codeTreeState());
            }
        }
    }

    @Test
    void capturedSolutionPortCancelsInFlightAndNewScansAfterSessionClose() throws Exception {
        final var mapper = new ObjectMapper();
        final var reference = project();
        final var started = new CountDownLatch(1);
        final var release = new CountDownLatch(1);
        try (var worker = Executors.newSingleThreadExecutor();
                var factory =
                        new DefaultProjectSessionFactory(
                                new ProjectLocalStudioStateStore(mapper),
                                new ProjectLocalStudioSetupStore(mapper),
                                new RecordingLsp(),
                                new ProjectAccessRegistry(),
                                new ControlledOperations(),
                                AutomationConnectionLifecycle.none(),
                                AgentIntegrationPreparation.unavailable(),
                                requested -> {
                                    assertSame(reference, requested);
                                    return Optional.of(cancelled -> {
                                        started.countDown();
                                        try {
                                            assertTrue(release.await(5, TimeUnit.SECONDS));
                                        } catch (InterruptedException interrupted) {
                                            throw new AssertionError(interrupted);
                                        }
                                        assertTrue(cancelled.getAsBoolean());
                                        return new ProjectSolution.Snapshot(
                                                Optional.empty(),
                                                requested.name(),
                                                ProjectSolution.State.COMPLETE,
                                                List.of(),
                                                List.of(),
                                                List.of(),
                                                List.of(),
                                                Optional.empty());
                                    });
                                })) {
            final var session = factory.open(reference);
            final var service = session.solution().orElseThrow();
            final var pending = worker.submit(() -> service.scan(() -> false));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                session.close();
            } finally {
                release.countDown();
            }
            final var rejected =
                    assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(CancellationException.class, rejected.getCause());
            assertThrows(CancellationException.class, () -> service.scan(() -> false));
        }
    }

    @Test
    void capturedInstalledSourcesPortStopsAcceptingCallsAfterTheProjectCloses() {
        final var mapper = new ObjectMapper();
        final var reference = project();
        final var snapshot =
                new ProjectBundledSources.Snapshot(
                        new ProjectBundledSources.Selection(
                                reference.languageId(),
                                reference.stdlibVersion(),
                                reference.target()),
                        List.of());
        try (var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        new ProjectLocalStudioSetupStore(mapper),
                        new RecordingLsp(),
                        new ProjectAccessRegistry(),
                        new ControlledOperations(),
                        AutomationConnectionLifecycle.none(),
                        AgentIntegrationPreparation.unavailable(),
                        requested -> Optional.empty(),
                        requested -> {
                            assertEquals(reference, requested);
                            return Optional.of(cancelled -> {
                                assertFalse(cancelled.getAsBoolean());
                                return snapshot;
                            });
                        })) {
            final var session = factory.open(reference);
            final var installed = session.bundledSources().orElseThrow();
            assertSame(snapshot, installed.scan(() -> false));
            assertThrows(CancellationException.class, () -> installed.scan(() -> true));
            session.close();
            assertThrows(CancellationException.class, () -> installed.scan(() -> false));
        }
    }

    @Test
    void capturedReaderForwardsPreparationAndCancelsInFlightAndNewOpensOnClose() throws Exception {
        final var mapper = new ObjectMapper();
        final var reference = project();
        final var started = new CountDownLatch(1);
        final var release = new CountDownLatch(1);
        final var request = new ProjectSourceReader.FileEntry("source.pbs");
        final var raw =
                new ProjectSourceReader.Snapshot(
                        "source",
                        "source.pbs",
                        ProjectSourceReader.Origin.PROJECT,
                        "pbs",
                        "",
                        new ProjectSourceReader.Format(
                                false, ProjectSourceReader.LineEndings.NONE, false, "digest", 0));
        final ProjectSourceReader legacy = (requested, cancelled) -> raw;
        assertEquals(
                new ProjectSourceReader.Prepared(raw, Optional.empty()),
                legacy.readPrepared(request, () -> false));
        final var initial =
                new ProjectSourceReader.Prepared(
                        raw, Optional.of(new ViewPresentation(List.of(), List.of(), false)));
        final var blockPreparation = new AtomicBoolean();
        try (var worker = Executors.newSingleThreadExecutor();
                var factory =
                        new DefaultProjectSessionFactory(
                                new ProjectLocalStudioStateStore(mapper),
                                new ProjectLocalStudioSetupStore(mapper),
                                new RecordingLsp(),
                                new ProjectAccessRegistry(),
                                new ControlledOperations(),
                                AutomationConnectionLifecycle.none(),
                                AgentIntegrationPreparation.unavailable(),
                                ignored -> Optional.empty(),
                                ignored -> Optional.empty(),
                                requested -> {
                                    assertSame(reference, requested);
                                    return Optional.of(
                                            new ProjectSourceReader() {
                                                @Override
                                                public Result read(
                                                        Request requestedSource,
                                                        BooleanSupplier cancelled) {
                                                    assertEquals(request, requestedSource);
                                                    return raw;
                                                }

                                                @Override
                                                public Prepared readPrepared(
                                                        Request requestedSource,
                                                        BooleanSupplier cancelled) {
                                                    assertEquals(request, requestedSource);
                                                    if (!blockPreparation.get()) return initial;
                                                    started.countDown();
                                                    try {
                                                        assertTrue(
                                                                release.await(5, TimeUnit.SECONDS));
                                                    } catch (InterruptedException interrupted) {
                                                        throw new AssertionError(interrupted);
                                                    }
                                                    assertTrue(cancelled.getAsBoolean());
                                                    return initial;
                                                }
                                            });
                                })) {
            final var session = factory.open(reference);
            final var service = session.sourceReader().orElseThrow();
            assertSame(raw, service.read(request, () -> false));
            assertSame(initial, service.readPrepared(request, () -> false));
            blockPreparation.set(true);
            assertThrows(CancellationException.class, () -> service.read(request, () -> true));
            assertThrows(
                    CancellationException.class, () -> service.readPrepared(request, () -> true));
            assertEquals(1, started.getCount());

            final var pending = worker.submit(() -> service.readPrepared(request, () -> false));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                session.close();
            } finally {
                release.countDown();
            }
            final var rejected =
                    assertThrows(ExecutionException.class, () -> pending.get(5, TimeUnit.SECONDS));
            assertInstanceOf(CancellationException.class, rejected.getCause());
            assertThrows(CancellationException.class, () -> service.read(request, () -> false));
            assertThrows(
                    CancellationException.class, () -> service.readPrepared(request, () -> false));
        }
    }

    @Test
    void closeAggregatesCleanupFailures() {
        final var mapper = new ObjectMapper();
        final var lsp = new RecordingLsp();
        lsp.failShutdown = true;
        final var session =
                new DefaultProjectSessionFactory(
                                new ProjectLocalStudioStateStore(mapper),
                                new ProjectLocalStudioSetupStore(mapper),
                                lsp,
                                new ProjectAccessRegistry(),
                                new ControlledOperations())
                        .open(project());
        final var failure = assertThrows(IllegalStateException.class, session::close);
        assertEquals("lsp shutdown", failure.getMessage());
    }

    private ProjectReference project() {
        return new ProjectReference(
                "Example", "1.0.0", "pbs", 1, ProjectTarget.Game, temporaryDirectory);
    }

    @Test
    void factoryTeardownClosesEveryOwnedSessionAndRejectsNewOpens() throws Exception {
        var mapper = new ObjectMapper();
        var lsp = new RecordingLsp();
        var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        new ProjectLocalStudioSetupStore(mapper),
                        lsp,
                        new ProjectAccessRegistry(),
                        new ControlledOperations());
        var first = factory.open(project());
        var other =
                new ProjectReference(
                        "Other",
                        "1",
                        "pbs",
                        1,
                        ProjectTarget.Game,
                        Files.createDirectory(temporaryDirectory.resolve("other")));
        var second = factory.open(other);
        first.automation().grant(false).toCompletableFuture().join();
        first.automation().acquire();
        second.automation().grant(false).toCompletableFuture().join();
        factory.close();
        factory.close();
        assertTrue(first.automation().snapshot().closed());
        assertTrue(second.automation().snapshot().closed());
        assertEquals(2, lsp.shutdowns);
        assertThrows(IllegalStateException.class, () -> factory.open(project()));
    }

    @Test
    void factoryTeardownAttemptsOtherProjectsEvenWhenOneCloseFails() throws Exception {
        var mapper = new ObjectMapper();
        var lsp = new RecordingLsp();
        lsp.failShutdown = true;
        var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        new ProjectLocalStudioSetupStore(mapper),
                        lsp,
                        new ProjectAccessRegistry(),
                        new ControlledOperations());
        factory.open(project());
        factory.open(
                new ProjectReference(
                        "Other",
                        "1",
                        "pbs",
                        1,
                        ProjectTarget.Game,
                        Files.createDirectory(temporaryDirectory.resolve("other"))));
        var failure = assertThrows(IllegalStateException.class, factory::close);
        assertEquals(1, failure.getSuppressed().length);
        assertEquals(2, lsp.shutdowns);
        assertThrows(IllegalStateException.class, factory::close);
        assertEquals(4, lsp.shutdowns);
        lsp.failShutdown = false;
        factory.close();
        factory.close();
        assertEquals(6, lsp.shutdowns);
    }

    @Test
    void failedBootNeverPublishesAnOpenProjectAndRemovesItsRegistration() {
        var mapper = new ObjectMapper();
        var access = new ProjectAccessRegistry();
        var lsp =
                new LspLifecyclePort() {
                    @Override
                    public void boot(ProjectReference project) {
                        assertThrows(
                                AutomationException.class,
                                () -> access.requireOpenRoot(project.rootPath()));
                        throw new IllegalStateException("boot failed");
                    }

                    @Override
                    public void shutdown(ProjectReference project) {}
                };
        var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        new ProjectLocalStudioSetupStore(mapper),
                        lsp,
                        access,
                        new ControlledOperations());
        assertThrows(IllegalStateException.class, () -> factory.open(project()));
        assertThrows(AutomationException.class, () -> access.requireOpenRoot(project().rootPath()));
        var registration = access.register(project().rootPath(), () -> () -> {}, () -> true);
        registration.unsubscribe();
    }

    @Test
    void openingPublishesProjectConnectionAndRemainsManualEvenWhenPreparationIsIncomplete() {
        var mapper = new ObjectMapper();
        var calls = new ArrayList<Path>();
        var published = new AtomicInteger();
        try (var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        new ProjectLocalStudioSetupStore(mapper),
                        new RecordingLsp(),
                        new ProjectAccessRegistry(),
                        new ControlledOperations(),
                        root -> {
                            published.incrementAndGet();
                            return AutomationConnectionLifecycle.none().prepare(root);
                        },
                        root -> {
                            calls.add(root);
                            return new p.studio.api.automation.AgentIntegrationPreparation.Result(
                                    false, "Installation missing");
                        })) {
            var first = factory.open(project());
            assertEquals(List.of(project().rootPath()), calls);
            assertTrue(first.automation().snapshot().manualAllowed());
            assertNull(first.automation().snapshot().task());
            assertEquals(1, published.get());
            first.close();
            var reopened = factory.open(project());
            assertEquals(2, calls.size());
            assertTrue(reopened.automation().snapshot().manualAllowed());
        }
    }

    @Test
    void explicitDisabledIntegrationIsPreservedOnOpen() {
        var mapper = new ObjectMapper();
        var setup = new ProjectLocalStudioSetupStore(mapper);
        setup.save(
                project(),
                new ProjectLocalStudioSetup(
                        null, null, new AgentIntegrationSetup(1, false, "codex")));
        try (var factory =
                new DefaultProjectSessionFactory(
                        new ProjectLocalStudioStateStore(mapper),
                        setup,
                        new RecordingLsp(),
                        new ProjectAccessRegistry(),
                        new ControlledOperations(),
                        AutomationConnectionLifecycle.none(),
                        root -> {
                            throw new AssertionError(
                                    "Disabled integration must not be prepared automatically");
                        })) {
            assertTrue(factory.open(project()).automation().snapshot().manualAllowed());
            assertFalse(setup.load(project()).agentIntegration().enabled());
        }
    }

    private static final class RecordingLsp implements LspLifecyclePort {
        int boots;
        int shutdowns;
        boolean failShutdown;

        @Override
        public void boot(ProjectReference project) {
            boots++;
        }

        @Override
        public void shutdown(ProjectReference project) {
            shutdowns++;
            if (failShutdown) throw new IllegalStateException("lsp shutdown");
        }
    }
}
