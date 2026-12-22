package p.studio.core.session;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSolution;
import p.studio.api.project.ProjectSourceCreation;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.session.ProjectSession;
import p.studio.api.session.ProjectSessionFactory;
import p.studio.core.execution.DefaultExecutionSession;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;

public final class DefaultProjectSessionFactory implements ProjectSessionFactory, AutoCloseable {
    private final java.util.Set<ProjectSession> sessions = new java.util.HashSet<>();
    private boolean closed;
    private final ProjectLocalStudioStateStore stateStore;
    private final ProjectLocalStudioSetupStore setupStore;
    private final LspLifecyclePort lsp;
    private final p.studio.core.project.ProjectAccessRegistry access;
    private final p.studio.api.operation.OperationExecutor operations;
    private final p.studio.api.automation.AutomationConnectionLifecycle connections;
    private final p.studio.api.automation.AgentIntegrationPreparation preparation;
    private final Function<ProjectReference, Optional<ProjectSolution>> solutions;
    private final Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources;
    private final Function<ProjectReference, Optional<ProjectSourceReader>> sourceReaders;
    private final Function<ProjectReference, Optional<ProjectSourceCreation>> sourceCreation;
    private java.nio.file.Path documentStorage =
            java.nio.file.Path.of(
                    System.getProperty("user.home"), ".prometeu-studio", "document-recovery");

    public synchronized void setDocumentStorage(java.nio.file.Path storage) {
        if (!sessions.isEmpty()) throw new IllegalStateException("Projects are open");
        this.documentStorage = java.util.Objects.requireNonNull(storage);
    }

    private p.studio.api.automation.EvidenceTools evidence;

    public void setEvidenceTools(p.studio.api.automation.EvidenceTools tools) {
        evidence = tools;
    }

    private p.studio.api.automation.GuestTestTools tests;
    private p.studio.api.assets.AssetAuthoringService assetAuthoring;
    private Function<ProjectSession, p.studio.api.assets.GlyphBanks> glyphBanks;
    private Function<ProjectSession, p.studio.api.assets.SoundBanks> soundBanks;
    private Function<ProjectSession, p.studio.api.assets.ProjectData> data;

    public void setSoundBanks(Function<ProjectSession, p.studio.api.assets.SoundBanks> factory) {
        soundBanks = factory;
    }

    public void setProjectData(Function<ProjectSession, p.studio.api.assets.ProjectData> factory) {
        data = factory;
    }

    public void setGlyphBanks(Function<ProjectSession, p.studio.api.assets.GlyphBanks> factory) {
        glyphBanks = factory;
    }

    private p.studio.language.api.LanguageCatalog editorLanguages;

    public void setEditorLanguages(p.studio.language.api.LanguageCatalog catalog) {
        editorLanguages = catalog;
    }

    public void setAssetAuthoring(p.studio.api.assets.AssetAuthoringService service) {
        assetAuthoring = service;
    }

    public void setGuestTestTools(p.studio.api.automation.GuestTestTools tools) {
        tests = tools;
    }

    public DefaultProjectSessionFactory(
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore,
            LspLifecyclePort lsp,
            p.studio.core.project.ProjectAccessRegistry access,
            p.studio.api.operation.OperationExecutor operations) {
        this(
                stateStore,
                setupStore,
                lsp,
                access,
                operations,
                p.studio.api.automation.AutomationConnectionLifecycle.none());
    }

    public DefaultProjectSessionFactory(
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore,
            LspLifecyclePort lsp,
            p.studio.core.project.ProjectAccessRegistry access,
            p.studio.api.operation.OperationExecutor operations,
            p.studio.api.automation.AutomationConnectionLifecycle connections) {
        this(
                stateStore,
                setupStore,
                lsp,
                access,
                operations,
                connections,
                p.studio.api.automation.AgentIntegrationPreparation.unavailable());
    }

    public DefaultProjectSessionFactory(
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore,
            LspLifecyclePort lsp,
            p.studio.core.project.ProjectAccessRegistry access,
            p.studio.api.operation.OperationExecutor operations,
            p.studio.api.automation.AutomationConnectionLifecycle connections,
            p.studio.api.automation.AgentIntegrationPreparation preparation) {
        this(
                stateStore,
                setupStore,
                lsp,
                access,
                operations,
                connections,
                preparation,
                ignored -> Optional.empty());
    }

    public DefaultProjectSessionFactory(
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore,
            LspLifecyclePort lsp,
            p.studio.core.project.ProjectAccessRegistry access,
            p.studio.api.operation.OperationExecutor operations,
            p.studio.api.automation.AutomationConnectionLifecycle connections,
            p.studio.api.automation.AgentIntegrationPreparation preparation,
            Function<ProjectReference, Optional<ProjectSolution>> solutions) {
        this(
                stateStore,
                setupStore,
                lsp,
                access,
                operations,
                connections,
                preparation,
                solutions,
                ignored -> Optional.empty());
    }

    public DefaultProjectSessionFactory(
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore,
            LspLifecyclePort lsp,
            p.studio.core.project.ProjectAccessRegistry access,
            p.studio.api.operation.OperationExecutor operations,
            p.studio.api.automation.AutomationConnectionLifecycle connections,
            p.studio.api.automation.AgentIntegrationPreparation preparation,
            Function<ProjectReference, Optional<ProjectSolution>> solutions,
            Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources) {
        this(
                stateStore,
                setupStore,
                lsp,
                access,
                operations,
                connections,
                preparation,
                solutions,
                bundledSources,
                ignored -> Optional.empty());
    }

    public DefaultProjectSessionFactory(
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore,
            LspLifecyclePort lsp,
            p.studio.core.project.ProjectAccessRegistry access,
            p.studio.api.operation.OperationExecutor operations,
            p.studio.api.automation.AutomationConnectionLifecycle connections,
            p.studio.api.automation.AgentIntegrationPreparation preparation,
            Function<ProjectReference, Optional<ProjectSolution>> solutions,
            Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources,
            Function<ProjectReference, Optional<ProjectSourceReader>> sourceReaders) {
        this(
                stateStore,
                setupStore,
                lsp,
                access,
                operations,
                connections,
                preparation,
                solutions,
                bundledSources,
                sourceReaders,
                ignored -> Optional.empty());
    }

    public DefaultProjectSessionFactory(
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetupStore setupStore,
            LspLifecyclePort lsp,
            p.studio.core.project.ProjectAccessRegistry access,
            p.studio.api.operation.OperationExecutor operations,
            p.studio.api.automation.AutomationConnectionLifecycle connections,
            p.studio.api.automation.AgentIntegrationPreparation preparation,
            Function<ProjectReference, Optional<ProjectSolution>> solutions,
            Function<ProjectReference, Optional<ProjectBundledSources>> bundledSources,
            Function<ProjectReference, Optional<ProjectSourceReader>> sourceReaders,
            Function<ProjectReference, Optional<ProjectSourceCreation>> sourceCreation) {
        this.preparation = Objects.requireNonNull(preparation);
        this.sourceReaders = Objects.requireNonNull(sourceReaders);
        this.sourceCreation = Objects.requireNonNull(sourceCreation);
        this.bundledSources = Objects.requireNonNull(bundledSources);
        this.solutions = Objects.requireNonNull(solutions);
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.setupStore = Objects.requireNonNull(setupStore, "setupStore");
        this.lsp = Objects.requireNonNull(lsp, "lsp");
        this.access = Objects.requireNonNull(access);
        this.operations = Objects.requireNonNull(operations);
        this.connections = Objects.requireNonNull(connections);
    }

    @Override
    public synchronized ProjectSession open(ProjectReference projectReference) {
        return openProject(projectReference);
    }

    @Override
    public synchronized ProjectSession openForPlay(ProjectReference projectReference) {
        return openProject(projectReference);
    }

    private ProjectSession openProject(ProjectReference projectReference) {
        if (closed) throw new IllegalStateException("Project sessions are closing");
        final ProjectReference project =
                Objects.requireNonNull(projectReference, "projectReference");
        final var solution = solutions.apply(project);
        final var installed = bundledSources.apply(project);
        final var readers = sourceReaders.apply(project);
        final var creation = sourceCreation.apply(project);
        final var setup = setupStore.load(project);
        // Project services are available independently of an integrated editing activity.
        if (setup.agentIntegration().enabled()) preparation.prepare(project.rootPath());
        LspLifecyclePort lifecycle = lsp;
        final var state = stateStore.load(project);
        var automation = new DefaultAutomationSession(project.rootPath(), operations, connections);
        final java.util.Optional<p.studio.api.session.ProjectDocuments> documents;
        if (readers.isPresent()) {
            try {
                var reader = readers.orElseThrow();
                if (System.getProperty("os.name", "").startsWith("Windows"))
                    throw new p.studio.api.session.ProjectDocumentStorageException(
                            "Private document recovery is unavailable on Windows", true, null);
                var installedOrigins =
                        reader instanceof InstalledDocumentOrigins origins ? origins : null;
                var owned =
                        ProjectDocumentSessionFactory.open(
                                project.rootPath(),
                                documentStorage,
                                project.languageId(),
                                java.util.Map.of(),
                                installedOrigins);
                var adapter = owned.adapter(automation::enterManual, installedOrigins, reader);
                adapter.configureControlGeneration(automation::documentPreparationGeneration);
                documents = java.util.Optional.of(adapter);
            } catch (java.io.IOException failure) {
                readers.ifPresent(ProjectSourceReader::close);
                throw new p.studio.api.session.ProjectDocumentStorageException(
                        "Document session could not be opened", false, failure);
            } catch (RuntimeException failure) {
                readers.ifPresent(ProjectSourceReader::close);
                throw failure;
            }
        } else {
            documents = java.util.Optional.empty();
        }
        var ready = new java.util.concurrent.atomic.AtomicBoolean();
        var execution = new DefaultExecutionSession();
        var registration =
                access.register(
                        project.rootPath(),
                        automation::enterManual,
                        () -> ready.get() && !automation.snapshot().closed(),
                        automation,
                        execution);
        try {
            lifecycle.boot(project);
        } catch (RuntimeException failure) {
            registration.unsubscribe();
            documents.ifPresent(value -> {
                if (value instanceof ProjectDocumentAdapter current) current.dispose();
            });
            readers.ifPresent(ProjectSourceReader::close);
            throw failure;
        }
        try {
            if (documents.isPresent()) {
                final var editor = documents.orElseThrow();
                if (editor instanceof ProjectDocumentAdapter current) {
                    lifecycle.bindEditorDocuments(project, current::languageDocuments);
                    automation.registerDocuments(current.handoff());

                } else throw new IllegalStateException("Unsupported document session");
            } else {
                automation.registerDocuments(lifecycle.documents(project, automation::enterManual));
            }
        } catch (RuntimeException failure) {
            registration.unsubscribe();
            documents.ifPresent(value -> {
                if (value instanceof ProjectDocumentAdapter current) current.dispose();
            });
            readers.ifPresent(ProjectSourceReader::close);
            try {
                lifecycle.shutdown(project);
            } catch (RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        ready.set(true);
        automation.openProjectConnection();
        var session =
                new DefaultProjectSession(
                        project,
                        stateStore,
                        setup,
                        execution,
                        lifecycle,
                        state,
                        automation,
                        () -> {
                            registration.unsubscribe();
                            synchronized (DefaultProjectSessionFactory.this) {
                                sessions.removeIf(s -> s.automation() == automation);
                            }
                        },
                        solution,
                        installed,
                        readers,
                        documents,
                        creation);
        if (editorLanguages != null
                && documents.orElse(null) instanceof ProjectDocumentAdapter adapter) {
            session.highlightContext()
                    .ifPresent(
                            context -> adapter.configureSemanticRename(context, editorLanguages));
        }
        session.setEvidenceTools(evidence);
        session.setGuestTestTools(tests);
        session.setAssetAuthoring(assetAuthoring);
        p.studio.api.automation.ProjectAccess libraryAccess =
                path -> {
                    if (session.automation().snapshot().closed())
                        throw new IllegalStateException("Project closed");
                    return access.enterManual(path);
                };
        p.studio.api.automation.ProjectAccess imageAccess =
                path -> {
                    if (session.automation().snapshot().closed())
                        throw new IllegalStateException("Project closed");
                    return access.imageTaskAdmitted(path) ? () -> {} : access.enterManual(path);
                };
        session.setImages(
                new p.studio.core.assets.FileImageLibrary(project.rootPath(), imageAccess));
        access.registerImages(
                project.rootPath(),
                session.images().orElseThrow(),
                session.imageDrafts().orElseThrow());
        session.setWaves(
                new p.studio.core.assets.FileWavLibrary(project.rootPath(), libraryAccess));
        if (soundBanks != null) session.setSoundBanks(soundBanks.apply(session));
        if (data != null) session.setProjectData(data.apply(session));
        if (glyphBanks != null) session.setGlyphBanks(glyphBanks.apply(session));
        sessions.add(session);
        return session;
    }

    /** Application teardown must stop projects before their executors and LSP dependencies. */
    @Override
    public void close() {
        final java.util.List<ProjectSession> owned;
        synchronized (this) {
            closed = true;
            owned = java.util.List.copyOf(sessions);
        }
        RuntimeException failure = null;
        for (var session : owned) {
            try {
                session.close();
            } catch (RuntimeException error) {
                if (failure == null) failure = error;
                else failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }
}
