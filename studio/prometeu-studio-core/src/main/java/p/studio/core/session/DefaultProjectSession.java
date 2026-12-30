package p.studio.core.session;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import p.studio.api.execution.ExecutionSession;
import p.studio.api.project.ArenaBehaviourProvider;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectFiles;
import p.studio.api.project.ProjectLocalStudioSetup;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectPrefabLibrary;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSolution;
import p.studio.api.project.ProjectSourceCreation;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ScenePlayComposition;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectSession;
import p.studio.core.project.ProjectFileTree;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.project.ProjectPrefabFiles;
import p.studio.core.project.ScenePlayCompositionFiles;

public final class DefaultProjectSession implements ProjectSession {
    private final ProjectReference project;
    private final ProjectPrefabLibrary prefabs;
    private final ProjectFiles files;
    private final Optional<ProjectSolution> solution;
    private final Optional<ProjectBundledSources> bundledSources;
    private final Optional<ProjectSourceReader> sourceReader;
    private final Optional<ProjectSourceCreation> sourceCreation;
    private final Optional<ProjectDocuments> documents;
    private final Optional<p.studio.api.session.ProjectHighlightContext> highlightContext;
    private final ProjectLocalStudioStateStore stateStore;
    private final ProjectLocalStudioSetup setup;
    private final ExecutionSession execution;
    private volatile ProjectLocalStudioState state;
    private volatile boolean closed;
    private volatile boolean closing;
    private p.studio.api.automation.EvidenceTools evidence;

    void setEvidenceTools(p.studio.api.automation.EvidenceTools tools) {
        evidence = tools;
    }

    @Override
    public java.util.Optional<p.studio.api.automation.EvidenceTools> evidenceTools() {
        return java.util.Optional.ofNullable(evidence);
    }

    private p.studio.api.automation.GuestTestTools tests;
    private p.studio.api.assets.GlyphBanks glyphBanks;
    private p.studio.api.assets.SoundBanks soundBanks;
    private p.studio.api.assets.ProjectData data;

    void setSoundBanks(p.studio.api.assets.SoundBanks banks) {
        soundBanks = banks;
    }

    void setProjectData(p.studio.api.assets.ProjectData service) {
        data = service;
    }

    @Override
    public Optional<p.studio.api.assets.SoundBanks> soundBanks() {
        return Optional.ofNullable(soundBanks);
    }

    @Override
    public Optional<p.studio.api.assets.ProjectData> data() {
        return Optional.ofNullable(data);
    }

    void setGlyphBanks(p.studio.api.assets.GlyphBanks banks) {
        glyphBanks = banks;
    }

    @Override
    public Optional<p.studio.api.assets.GlyphBanks> glyphBanks() {
        return Optional.ofNullable(glyphBanks);
    }

    private p.studio.api.assets.WavLibrary waves;

    void setWaves(p.studio.api.assets.WavLibrary library) {
        waves = library;
    }

    @Override
    public Optional<p.studio.api.assets.WavLibrary> waves() {
        return Optional.ofNullable(waves);
    }

    private p.studio.api.assets.ImageLibrary images;
    private p.studio.api.assets.ImageDrafts imageDrafts;

    void setImages(p.studio.api.assets.ImageLibrary library) {
        images = library;
        imageDrafts = new p.studio.core.assets.ImageDraftStore(library);
    }

    @Override
    public Optional<p.studio.api.assets.ImageLibrary> images() {
        return Optional.ofNullable(images);
    }

    @Override
    public Optional<p.studio.api.assets.ImageDrafts> imageDrafts() {
        return Optional.ofNullable(imageDrafts);
    }

    private p.studio.api.assets.AssetAuthoringService assetAuthoring;

    void setAssetAuthoring(p.studio.api.assets.AssetAuthoringService service) {
        assetAuthoring = service;
    }

    @Override
    public java.util.Optional<p.studio.api.assets.AssetAuthoringService> assetAuthoring() {
        return java.util.Optional.ofNullable(assetAuthoring);
    }

    void setGuestTestTools(p.studio.api.automation.GuestTestTools tools) {
        tests = tools;
    }

    @Override
    public java.util.Optional<p.studio.api.automation.GuestTestTools> guestTestTools() {
        return java.util.Optional.ofNullable(tests);
    }

    private final DefaultAutomationSession automation;
    private final ArenaBehaviourProvider arenaBehaviours;
    private final p.studio.api.operation.OperationSubscription accessRegistration;

    DefaultProjectSession(
            ProjectReference project,
            ProjectLocalStudioStateStore stateStore,
            ProjectLocalStudioSetup setup,
            ExecutionSession execution,
            ProjectLocalStudioState state,
            DefaultAutomationSession automation,
            p.studio.api.operation.OperationSubscription accessRegistration,
            Optional<ProjectSolution> solution,
            Optional<ProjectBundledSources> bundledSources,
            Optional<ProjectSourceReader> sourceReader,
            Optional<? extends ProjectDocuments> documents,
            Optional<ProjectSourceCreation> sourceCreation) {
        this.project = Objects.requireNonNull(project, "project");
        this.arenaBehaviours = ArenaBehaviourProvider.forLanguage(project.languageId());
        if (documents.orElse(null) instanceof ProjectDocumentAdapter adapter
                && adapter.scenes() != null) {
            var scenes = adapter.scenes();
            this.prefabs =
                    new ProjectPrefabFiles(
                            project.rootPath(),
                            arenaBehaviours,
                            new p.studio.api.project.PrefabSceneCoordinator() {
                                @Override
                                public <T> T execute(java.util.function.Supplier<T> action) {
                                    return scenes.coordinatePrefab(action);
                                }
                            });
        } else this.prefabs = new ProjectPrefabFiles(project.rootPath(), arenaBehaviours);
        var tree = new ProjectFileTree(project.rootPath());
        this.files = cancelled -> tree.scan(() -> closed || cancelled.getAsBoolean());
        this.solution =
                solution.map(service -> cancelled -> scanWhileOpen(cancelled, service::scan));
        this.bundledSources =
                bundledSources.map(service -> cancelled -> scanWhileOpen(cancelled, service::scan));
        this.sourceReader =
                sourceReader.map(service ->
                        new ProjectSourceReader() {
                            @Override
                            public Result read(Request request, BooleanSupplier cancelled) {
                                return scanWhileOpen(
                                        () -> closing || cancelled.getAsBoolean(),
                                        gate -> service.read(request, gate));
                            }

                            @Override
                            public java.util.Map<String, Result> readInstalledBatch(
                                    java.util.Collection<String> ids, BooleanSupplier cancelled) {
                                return scanWhileOpen(
                                        () -> closing || cancelled.getAsBoolean(),
                                        gate -> service.readInstalledBatch(ids, gate));
                            }

                            @Override
                            public java.util.Map<SolutionSource, Result> readProjectMembers(
                                    java.util.Collection<SolutionSource> members,
                                    BooleanSupplier cancelled) {
                                return scanWhileOpen(
                                        () -> closing || cancelled.getAsBoolean(),
                                        gate -> service.readProjectMembers(members, gate));
                            }

                            @Override
                            public Optional<java.util.Set<SolutionSource>> dependencyMembership(
                                    java.util.Set<SolutionSource> candidates,
                                    BooleanSupplier cancelled) {
                                return scanWhileOpen(
                                        () -> closing || cancelled.getAsBoolean(),
                                        gate -> service.dependencyMembership(candidates, gate));
                            }

                            @Override
                            public DependencySources readDependencies(BooleanSupplier cancelled) {
                                return scanWhileOpen(
                                        () -> closing || cancelled.getAsBoolean(),
                                        service::readDependencies);
                            }

                            @Override
                            public AutoCloseable observeInstalled(
                                    InstalledSource source, Runnable changed) {
                                if (closing || closed) return () -> {};
                                return service.observeInstalled(
                                        source,
                                        () -> {
                                            if (!closing && !closed) changed.run();
                                        });
                            }

                            @Override
                            public boolean isCurrentInstalled(
                                    InstalledSource source,
                                    p.studio.api.project.SourceRevision revision) {
                                return !closing
                                        && !closed
                                        && service.isCurrentInstalled(source, revision);
                            }

                            @Override
                            public boolean publishCurrentInstalled(
                                    InstalledSource source,
                                    p.studio.api.project.SourceRevision revision,
                                    Runnable publish) {
                                return !closing
                                        && !closed
                                        && service.publishCurrentInstalled(
                                                source, revision, publish);
                            }

                            @Override
                            public void close() {
                                service.close();
                            }

                            @Override
                            public Prepared readPrepared(
                                    Request request, BooleanSupplier cancelled) {
                                return scanWhileOpen(
                                        () -> closing || cancelled.getAsBoolean(),
                                        gate -> service.readPrepared(request, gate));
                            }
                        });
        this.documents = documents.map(value -> value);
        this.highlightContext =
                this.documents.flatMap(value -> {
                    if (!(value instanceof ProjectDocumentAdapter adapter)
                            || this.solution.isEmpty()
                            || this.bundledSources.isEmpty()
                            || this.sourceReader.isEmpty()) return Optional.empty();
                    return Optional.of(
                            new DefaultProjectHighlightContext(
                                    project,
                                    adapter,
                                    this.solution.get(),
                                    this.bundledSources.get(),
                                    this.sourceReader.get()));
                });
        this.sourceCreation = sourceCreation;
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.setup = Objects.requireNonNull(setup, "setup");
        this.execution = Objects.requireNonNull(execution, "execution");
        this.state = Objects.requireNonNull(state, "state");
        this.automation = Objects.requireNonNull(automation);
        this.accessRegistration = Objects.requireNonNull(accessRegistration);
    }

    @Override
    public ProjectReference projectReference() {
        return project;
    }

    @Override
    public java.util.List<p.studio.api.project.EditorScene> listScenes() {
        if (documents.orElse(null) instanceof ProjectDocumentAdapter adapter
                && adapter.scenes() != null) {
            try {
                return adapter.scenes().list();
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }
        return p.studio.core.project.ProjectSceneFiles.list(project.rootPath(), arenaBehaviours);
    }

    @Override
    public ProjectLocalStudioState projectLocalStudioState() {
        return state;
    }

    @Override
    public p.studio.api.project.EditorScene createScene(String name) {
        if (documents.orElse(null) instanceof ProjectDocumentAdapter adapter
                && adapter.scenes() != null) {
            try {
                return adapter.scenes().create(name);
            } catch (java.io.IOException failure) {
                throw new java.io.UncheckedIOException(failure);
            }
        }
        return p.studio.core.project.ProjectSceneFiles.create(
                project.rootPath(), name, arenaBehaviours);
    }

    @Override
    public Optional<ScenePlayComposition> configuredScenePlay() {
        var root = project.rootPath();
        return ScenePlayCompositionFiles.configured(root)
                ? Optional.of(ScenePlayCompositionFiles.read(root))
                : Optional.empty();
    }

    @Override
    public void saveScenePlay(ScenePlayComposition composition) {
        ScenePlayCompositionFiles.save(project.rootPath(), composition);
    }

    @Override
    public ProjectPrefabLibrary prefabs() {
        return prefabs;
    }

    @Override
    public ProjectLocalStudioSetup projectLocalStudioSetup() {
        return setup;
    }

    @Override
    public ExecutionSession executionSession() {
        return execution;
    }

    @Override
    public p.studio.api.automation.AutomationSession automation() {
        return automation;
    }

    @Override
    public Optional<ProjectDocuments> documents() {
        return documents.map(value -> value);
    }

    @Override
    public Optional<p.studio.api.session.ProjectHighlightContext> highlightContext() {
        return highlightContext;
    }

    @Override
    public Optional<ProjectFiles> files() {
        return Optional.of(files);
    }

    @Override
    public Optional<ProjectSolution> solution() {
        return solution;
    }

    @Override
    public Optional<ProjectSourceReader> sourceReader() {
        return sourceReader;
    }

    @Override
    public Optional<ProjectSourceCreation> sourceCreation() {
        return sourceCreation;
    }

    @Override
    public Optional<ProjectBundledSources> bundledSources() {
        return bundledSources;
    }

    private <T> T scanWhileOpen(BooleanSupplier cancelled, Function<BooleanSupplier, T> scan) {
        final BooleanSupplier sessionCancelled = () -> closed || cancelled.getAsBoolean();
        if (sessionCancelled.getAsBoolean()) {
            throw new CancellationException();
        }
        final var result = scan.apply(sessionCancelled);
        if (sessionCancelled.getAsBoolean()) {
            throw new CancellationException();
        }
        return result;
    }

    @Override
    public p.studio.api.diagnostic.DiagnosticSources diagnosticSources() {
        return origin ->
                automation.snapshot().closed()
                        ? new p.studio.api.diagnostic.DiagnosticSources.Source(
                                "Project closed", null, "", 0, 0)
                        : p.studio.core.project.DiagnosticNavigation.read(
                                project.rootPath(), origin);
    }

    @Override
    public void replaceProjectLocalStudioState(ProjectLocalStudioState next) {
        state = Objects.requireNonNull(next, "state");
    }

    @Override
    public synchronized void saveProjectLocalStudioState() {
        if (!closed) stateStore.save(project, state);
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closing = true;
        try {
            if (documents.orElse(null) instanceof ProjectDocumentAdapter adapter)
                adapter.prepareSceneClose().toCompletableFuture().join();
            var cleanup = automation.closeAsync().toCompletableFuture().join();
            if (!cleanup.success()) throw new IllegalStateException(cleanup.diagnostic());
            RuntimeException failure = attempt(this::saveProjectLocalStudioState, null);
            failure = attempt(execution::close, failure);
            if (failure != null) throw failure;
            accessRegistration.unsubscribe();
            highlightContext.ifPresent(p.studio.api.session.ProjectHighlightContext::close);
            documents.ifPresent(value -> {
                if (value instanceof ProjectDocumentAdapter current) current.dispose();
            });
            sourceReader.ifPresent(ProjectSourceReader::close);
            closed = true;
        } finally {
            closing = false;
        }
    }

    private static RuntimeException attempt(Runnable action, RuntimeException prior) {
        try {
            action.run();
            return prior;
        } catch (RuntimeException failure) {
            if (prior == null) return failure;
            prior.addSuppressed(failure);
            return prior;
        }
    }
}
