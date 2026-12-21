// PLAN-17: retained for consultation only; remove when the replacement language service is ready.
package p.studio.app.lsp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.eclipse.lsp4j.services.*;
import p.studio.api.automation.*;
import p.studio.api.project.*;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService;
import p.studio.api.session.ProjectLanguageService.CallDirection;
import p.studio.api.session.ProjectLanguageService.CallHierarchyHandle;
import p.studio.api.session.ProjectLanguageService.CallHierarchyItem;
import p.studio.api.session.ProjectLanguageService.CallHierarchyResult;
import p.studio.api.session.ProjectLanguageService.CodeActionStatus;
import p.studio.api.session.ProjectLanguageService.CompletionSuggestion;
import p.studio.api.session.ProjectLanguageService.DefinitionResult;
import p.studio.api.session.ProjectLanguageService.DefinitionStatus;
import p.studio.api.session.ProjectLanguageService.DefinitionTarget;
import p.studio.api.session.ProjectLanguageService.EditorCodeAction;
import p.studio.api.session.ProjectLanguageService.EditorCodeActions;
import p.studio.api.session.ProjectLanguageService.EditorDocumentLink;
import p.studio.api.session.ProjectLanguageService.EditorSymbol;
import p.studio.api.session.ProjectLanguageService.NavigationIntent;
import p.studio.api.session.ProjectLanguageService.Position;
import p.studio.api.session.ProjectLanguageService.ReadOnlyView;
import p.studio.api.session.ProjectLanguageService.RenamePreparation;
import p.studio.api.session.ProjectLanguageService.RenameResult;
import p.studio.api.session.ProjectLanguageService.RenameStatus;
import p.studio.api.session.ProjectLanguageService.SelectionResult;
import p.studio.api.session.ProjectLanguageService.Severity;
import p.studio.api.session.ProjectLanguageService.Signature;
import p.studio.api.session.ProjectLanguageService.SignatureHelp;
import p.studio.api.session.ProjectLanguageService.SourceRange;
import p.studio.api.session.ProjectLanguageService.StructureResult;
import p.studio.api.session.ProjectLanguageService.StructureStatus;
import p.studio.api.session.ProjectLanguageService.SymbolKind;
import p.studio.api.session.ProjectLanguageService.SymbolResult;
import p.studio.api.session.ProjectLanguageService.SymbolStatus;
import p.studio.api.session.ProjectLanguageService.ViewDiagnostic;
import p.studio.api.session.ProjectLanguageService.ViewPresentation;
import p.studio.app.compiler.CompilerProjectBundledSources;
import p.studio.app.compiler.CompilerProjectSourceReader;
import p.studio.app.compiler.SourceTokenPresentation;
import p.studio.compiler.models.FrontendDocumentLayout;
import p.studio.compiler.models.ProjectOrganization.DocumentRef;
import p.studio.compiler.services.FrontendCallHierarchyItem;
import p.studio.compiler.services.FrontendSourceDocument;
import p.studio.compiler.source.diagnostics.ConsumedSources;
import p.studio.core.language.LanguageQueryExecution;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ScenePlayCompositionFiles;
import p.studio.core.project.SourceText;
import p.studio.core.session.LspLifecyclePort;
import p.studio.lsp.messages.BaselineCodeAction;
import p.studio.lsp.messages.BaselineCodeActionDiagnostic;
import p.studio.lsp.messages.BaselineHover;
import p.studio.lsp.messages.BaselineIssueSeverity;
import p.studio.lsp.messages.BaselineRenameEdit;
import p.studio.lsp.messages.BaselineServerDescription;
import p.studio.lsp.messages.DocumentPosition;
import p.studio.lsp.messages.LspProjectContext;
import p.studio.lsp.services.compiler.*;
import p.studio.lsp.services.protocol.*;

/** Project-owned language engine. No sockets, launchers, discovery files, or UI types. */
public final class InProcessLanguageWorkspace implements LspLifecyclePort, AutoCloseable {
    private final Map<Path, Workspace> projects = new ConcurrentHashMap<>();
    private final CompilerLanguageServiceBridge bridge;
    private final AutomationLspQueries queries;
    private final ProjectLocalStudioSetupStore editorSetup;
    private final UnaryOperator<ExternalSourceLanguageServer> protocol;
    private volatile boolean closed;

    private static final class Workspace {
        final ExternalSourceRegistry sources = new ExternalSourceRegistry();
        final Semaphore admission = new Semaphore(1, true);
        final Set<Connection> connections = ConcurrentHashMap.newKeySet();
        final Map<String, ProjectLanguageService.Document> editorVersions =
                new ConcurrentHashMap<>();
        final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
        final Queue<String> retiredViewerConsumers = new ConcurrentLinkedQueue<>();
        final TaskIdentity editor;
        final ProjectReference project;
        final ThreadPoolExecutor requests =
                executor("studio-editor-language", 16, this::releaseViewerConsumers);
        volatile boolean closing;
        volatile java.util.function.Supplier<ManualLease> editing;
        volatile Supplier<List<ProjectDocuments.Document>> editableDocuments;

        Workspace(ProjectReference project) {
            this.project = project;
            editor = new TaskIdentity(key(project.rootPath()), UUID.randomUUID().toString());
        }

        void retireViewerConsumer(String consumer) {
            if (closing) return;
            retiredViewerConsumers.add(consumer);
            try {
                requests.execute(this::releaseViewerConsumers);
            } catch (RejectedExecutionException fullOrClosing) {
                // The in-flight request drains when the queue is full. Shutdown clears the
                // registry.
            }
        }

        void releaseViewerConsumers() {
            for (String consumer;
                    !closing && (consumer = retiredViewerConsumers.poll()) != null; ) {
                sources.release(consumer, null);
            }
        }
    }

    public InProcessLanguageWorkspace(
            p.animation.GlyphBankLayoutSource layouts,
            p.animation.AnimationOriginNavigation navigation,
            ProjectCatalog catalog,
            ProjectKnowledge knowledge,
            ObjectMapper mapper) {
        this(layouts, navigation, catalog, knowledge, mapper, UnaryOperator.identity());
    }

    InProcessLanguageWorkspace(
            p.animation.GlyphBankLayoutSource layouts,
            p.animation.AnimationOriginNavigation navigation,
            ProjectCatalog catalog,
            ProjectKnowledge knowledge,
            ObjectMapper mapper,
            UnaryOperator<ExternalSourceLanguageServer> protocol) {
        bridge = new CompilerLanguageServiceBridge(layouts, navigation);
        queries = new AutomationLspQueries(this, catalog, knowledge, mapper);
        editorSetup = new ProjectLocalStudioSetupStore(mapper);
        this.protocol = Objects.requireNonNull(protocol);
    }

    public AutomationLspQueries savedQueries() {
        return queries;
    }

    private static ThreadPoolExecutor executor(String name, int capacity) {
        return executor(name, capacity, null);
    }

    private static ThreadPoolExecutor executor(String name, int capacity, Runnable afterTask) {
        return new ThreadPoolExecutor(
                1,
                1,
                0,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(capacity),
                Thread.ofPlatform().daemon().name(name + "-", 0).factory(),
                new ThreadPoolExecutor.AbortPolicy()) {
            @Override
            protected void afterExecute(Runnable task, Throwable failure) {
                super.afterExecute(task, failure);
                if (afterTask != null) afterTask.run();
            }
        };
    }

    private static Path key(Path root) {
        try {
            return root.toRealPath();
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Project root is unavailable", failure);
        }
    }

    static LspProjectContext context(ProjectReference project) {
        final var root = key(Objects.requireNonNull(project, "project").rootPath());
        return new LspProjectContext(root.toString(), project.languageId(), root);
    }

    @Override
    public synchronized void boot(ProjectReference project) {
        if (closed) throw new IllegalStateException("Language services are closing");
        Path root = key(project.rootPath());
        if (projects.putIfAbsent(root, new Workspace(project)) != null)
            throw new IllegalStateException("Project language service already open");
    }

    public boolean available(LspProjectContext context) {
        var w = projects.get(key(context.projectRoot()));
        return w != null && !w.closing && w.project.languageId().equals(context.languageId());
    }

    private Workspace require(LspProjectContext context) {
        var workspace = projects.get(key(context.projectRoot()));
        if (workspace == null
                || workspace.closing
                || !workspace.project.languageId().equals(context.languageId()))
            throw new AutomationException(
                    AutomationFailure.Code.LANGUAGE_SERVER_UNAVAILABLE,
                    "Project language service is not running");
        return workspace;
    }

    public void verify(Connection connection) {
        if (connection.workspace.closing || projects.get(connection.root) != connection.workspace)
            throw new AutomationException(
                    AutomationFailure.Code.CLOSED, "Project language session was closed");
    }

    Connection connect(
            LspProjectContext context,
            LanguageClient client,
            LanguageQueryExecution execution,
            Map<Path, String> overlays)
            throws Exception {
        var workspace = require(context);
        if (!workspace.admission.tryAcquire(
                Math.max(1, execution.deadlineNanos() - System.nanoTime()), TimeUnit.NANOSECONDS))
            throw new TimeoutException("Language admission budget expired");
        try {
            if (workspace.closing)
                throw new IllegalStateException("Project language service is closing");
            var connection =
                    new Connection(
                            key(context.projectRoot()),
                            workspace,
                            context,
                            client,
                            execution,
                            overlays);
            workspace.connections.add(connection);
            return connection;
        } catch (Throwable failure) {
            workspace.admission.release();
            throw failure;
        }
    }

    void endTask(TaskIdentity task, String consumer) {
        var workspace = projects.get(key(task.projectRoot()));
        if (workspace == null || workspace.closing) return;
        workspace.sources.connect(consumer, true);
        workspace.sources.release(consumer, null);
    }

    @Override
    public ProjectLanguageService language(ProjectReference project) {
        var context = context(project);
        var workspace = require(context);
        return new ProjectLanguageService() {
            @Override
            public CompletionStage<String> authoringResource(
                    p.studio.api.localization.ModuleResources.ResourceId resource,
                    java.util.Locale locale,
                    String original) {
                return submitViewerRequest(
                        workspace,
                        () -> false,
                        () -> {
                            var provider =
                                    p.studio.compiler.FrontendRegistryService.require(
                                            project.languageId());
                            var layout =
                                    p.studio.api.project.ProjectDependencyRoots.layoutForProject(
                                            project.rootPath());
                            return provider.authoringResources(
                                            project.rootPath(),
                                            layout.dependencies(),
                                            project.stdlibVersion(),
                                            layout.sourceRoots())
                                    .map(resources -> resources.resolve(resource, locale, original))
                                    .orElse(original);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<List<p.studio.api.localization.ModuleResources.Helper>>
                    authoringHelpers() {
                return submitViewerRequest(
                        workspace,
                        () -> false,
                        () -> {
                            var provider =
                                    p.studio.compiler.FrontendRegistryService.require(
                                            project.languageId());
                            var layout =
                                    p.studio.api.project.ProjectDependencyRoots.layoutForProject(
                                            project.rootPath());
                            return provider.authoringResources(
                                            project.rootPath(),
                                            layout.dependencies(),
                                            project.stdlibVersion(),
                                            layout.sourceRoots())
                                    .map(
                                            p.studio.compiler.services.FrontendAuthoringResources
                                                    ::helpers)
                                    .orElse(List.of());
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<Optional<ReadOnlyView>> openView(
                    ProjectSourceReader.Request request,
                    ProjectSourceReader.Snapshot snapshot,
                    BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> openViewer(workspace, context, request, snapshot, cancelled),
                        opened -> opened.ifPresent(ReadOnlyView::close));
            }

            @Override
            public Optional<ViewPresentation> editorLexicalPresentation(
                    ProjectDocuments.Document document, BooleanSupplier cancelled) {
                checkViewerRequest(workspace, cancelled);
                final var documents = workspace.editableDocuments;
                if (documents == null
                        || !document.available()
                        || !workspace.project.languageId().equals(document.languageId())
                        || documents.get().stream()
                                .noneMatch(value -> sameEditorRevision(value, document))
                        || !supportedOverlayText(document.text())) return Optional.empty();
                final Runnable checkCancelled = () -> checkViewerRequest(workspace, cancelled);
                final var result =
                        SourceTokenPresentation.lexical(
                                document.languageId(), document.text(), checkCancelled);
                checkCancelled.run();
                return documents.get().stream()
                                .anyMatch(value -> sameEditorRevision(value, document))
                        ? result
                        : Optional.empty();
            }

            @Override
            public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                    ProjectDocuments.Document document, BooleanSupplier cancelled) {
                if (workspace.editableDocuments == null || !document.bound())
                    return CompletableFuture.completedFuture(Optional.empty());
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            final var editors = liveEditors(workspace);
                            final var current =
                                    editors.stream()
                                            .filter(value -> sameEditorRevision(value, document))
                                            .findFirst();
                            if (current.isEmpty()
                                    || !workspace.project.languageId().equals(document.languageId())
                                    || !supportedOverlayText(document.text()))
                                return Optional.empty();
                            final BooleanSupplier invalid =
                                    () ->
                                            cancelled.getAsBoolean()
                                                    || !editors.equals(liveEditors(workspace));
                            final var path =
                                    context.projectRoot().resolve(current.orElseThrow().path());
                            final var viewerBridge =
                                    projectView(
                                            workspace,
                                            overlays(editorSnapshot(workspace, editors)));
                            checkViewerRequest(workspace, cancelled);
                            final var bound =
                                    viewerBridge.viewerProjectSource(
                                            context, path, document.text());
                            checkViewerRequest(workspace, invalid);
                            return bound.<ReadOnlyView>map(source -> {
                                final var tokens =
                                        viewerBridge.sourceSemanticTokens(context, source.source());
                                final var presentation =
                                        viewerPresentation(context, tokens, source, 0);
                                checkViewerRequest(workspace, invalid);
                                return new Viewer(
                                        workspace,
                                        context,
                                        source.source(),
                                        presentation,
                                        null,
                                        null,
                                        0,
                                        null,
                                        null,
                                        null,
                                        invalid);
                            });
                        },
                        opened -> opened.ifPresent(ReadOnlyView::close));
            }

            @Override
            public Optional<EditorLayout> editorLayout(
                    ProjectDocuments.Document document, BooleanSupplier cancelled) {
                checkViewerRequest(workspace, cancelled);
                if (!currentLayoutDocument(workspace, document)
                        || !supportedOverlayText(document.text())) return Optional.empty();
                final Runnable checkCancelled = () -> checkViewerRequest(workspace, cancelled);
                var layout = bridge.prepareDocumentLayout(context, document.text(), checkCancelled);
                checkCancelled.run();
                return currentLayoutDocument(workspace, document)
                        ? layout.map(LayoutDecisions::new)
                        : Optional.empty();
            }

            @Override
            public CompletionStage<Optional<String>> formatEditor(
                    ProjectDocuments.Document document,
                    EditorIndentationSetup indentation,
                    BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            if (!currentLayoutDocument(workspace, document)
                                    || !supportedOverlayText(document.text())) {
                                return Optional.empty();
                            }
                            final Runnable checkCancelled =
                                    () -> checkViewerRequest(workspace, cancelled);
                            var formatted =
                                    bridge.formatEditorDocument(
                                            context,
                                            document.text(),
                                            frontendIndentation(indentation),
                                            checkCancelled);
                            checkCancelled.run();
                            return currentLayoutDocument(workspace, document)
                                    ? formatted
                                    : Optional.empty();
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<List<CompletionSuggestion>> completeEditor(
                    ProjectDocuments.Document document,
                    Position caret,
                    String trigger,
                    BooleanSupplier cancelled) {
                return submitEditorRequest(
                        workspace,
                        context,
                        document,
                        cancelled,
                        List.of(),
                        description ->
                                description.completionSupported()
                                        && (trigger.isEmpty()
                                                || description
                                                        .completionTriggerCharacters()
                                                        .contains(trigger)),
                        (editorBridge, uri) -> {
                            final var result =
                                    editorBridge.completion(
                                            context,
                                            uri,
                                            document.text(),
                                            caret.line(),
                                            caret.character());
                            return result.items().stream()
                                    .flatMap(item ->
                                            item.textEdit().stream()
                                                    .map(edit ->
                                                            new CompletionSuggestion(
                                                                    item.label(),
                                                                    item.detail(),
                                                                    new Position(
                                                                            edit.startLine(),
                                                                            edit.startCharacter()),
                                                                    new Position(
                                                                            edit.endLine(),
                                                                            edit.endCharacter()),
                                                                    edit.newText())))
                                    .toList();
                        });
            }

            @Override
            public CompletionStage<DefinitionResult> definitionEditor(
                    ProjectDocuments.Document document,
                    Position position,
                    BooleanSupplier cancelled) {
                if (workspace.editableDocuments == null) {
                    return CompletableFuture.completedFuture(
                            new DefinitionResult(DefinitionStatus.UNSUPPORTED));
                }
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            if (!bridge.describeServer(context).definitionSupported()
                                    || !workspace
                                            .project
                                            .languageId()
                                            .equals(document.languageId())) {
                                return new DefinitionResult(DefinitionStatus.UNSUPPORTED);
                            }
                            final var editors = liveEditors(workspace);
                            if (editors.stream()
                                    .noneMatch(value -> sameEditorRevision(value, document))) {
                                return new DefinitionResult(DefinitionStatus.STALE);
                            }
                            if (!supportedOverlayText(document.text()))
                                return new DefinitionResult(DefinitionStatus.UNAVAILABLE);
                            final var view =
                                    projectView(
                                            workspace,
                                            overlays(editorSnapshot(workspace, editors)));
                            final var path =
                                    workspace.editor.projectRoot().resolve(document.path());
                            final Runnable checkCancelled =
                                    () -> checkViewerRequest(workspace, cancelled);
                            final var locations =
                                    view.editorNavigation(
                                            context,
                                            path,
                                            document.text(),
                                            position.line(),
                                            position.character(),
                                            checkCancelled);
                            final var result =
                                    navigationTargets(
                                            workspace, context, view, locations, checkCancelled);
                            return editors.equals(liveEditors(workspace))
                                    ? result
                                    : new DefinitionResult(DefinitionStatus.STALE);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<SymbolResult> documentSymbolsEditor(
                    ProjectDocuments.Document document, BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            if (workspace.editableDocuments == null
                                    || !document.bound()
                                    || !workspace.project.languageId().equals(document.languageId())
                                    || !bridge.describeServer(context).documentSymbolsSupported()) {
                                return new SymbolResult(SymbolStatus.UNSUPPORTED);
                            }
                            final var editors = boundEditorDocuments(workspace);
                            if (!editors.contains(document))
                                return new SymbolResult(SymbolStatus.STALE);
                            if (!supportedEditorOverlays(workspace, editors)
                                    || document.text().startsWith("\ufeff")) {
                                return new SymbolResult(SymbolStatus.UNAVAILABLE);
                            }
                            final var path = context.projectRoot().resolve(document.path());
                            final var view =
                                    projectView(
                                            workspace,
                                            overlays(editorSnapshot(workspace, editors)));
                            final Runnable check = () -> checkViewerRequest(workspace, cancelled);
                            final var symbols =
                                    view.editorDocumentSymbols(
                                            context, path, document.text(), check);
                            check.run();
                            if (!editors.equals(boundEditorDocuments(workspace)))
                                return new SymbolResult(SymbolStatus.STALE);
                            if (symbols.isEmpty())
                                return new SymbolResult(SymbolStatus.UNAVAILABLE);
                            final var target =
                                    new SymbolSource(
                                            document.sourceId(),
                                            document.path(),
                                            solutionSource(path),
                                            document.text(),
                                            0);
                            return new SymbolResult(
                                    SymbolStatus.READY,
                                    symbols.orElseThrow().stream()
                                            .map(symbol -> editorSymbol(symbol, target))
                                            .toList());
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<SymbolResult> workspaceSymbolsEditor(
                    String query, BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            if (!bridge.describeServer(context).workspaceSymbolsSupported()) {
                                return new SymbolResult(SymbolStatus.UNSUPPORTED);
                            }
                            final var editors = boundEditorDocuments(workspace);
                            if (!supportedEditorOverlays(workspace, editors))
                                return new SymbolResult(SymbolStatus.UNAVAILABLE);
                            final var revisions = editorSnapshot(workspace);
                            final var view = projectView(workspace, overlays(revisions));
                            final Runnable check = () -> checkViewerRequest(workspace, cancelled);
                            final var symbols = view.editorWorkspaceSymbols(context, query, check);
                            check.run();
                            if (!editors.equals(boundEditorDocuments(workspace))
                                    || !revisions.equals(editorSnapshot(workspace))) {
                                return new SymbolResult(SymbolStatus.STALE);
                            }
                            if (symbols.isEmpty())
                                return new SymbolResult(SymbolStatus.UNAVAILABLE);
                            final var result =
                                    workspaceSymbols(
                                            workspace, symbols.orElseThrow(), revisions, check);
                            return revisions.equals(editorSnapshot(workspace))
                                    ? result
                                    : new SymbolResult(SymbolStatus.STALE);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<DefinitionResult> behaviourDefinition(
                    String module, String name, BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            if (module == null
                                    || name == null
                                    || !module.startsWith("@")
                                    || !module.contains(":")) {
                                return new DefinitionResult(DefinitionStatus.UNAVAILABLE);
                            }
                            final int separator = module.indexOf(':');
                            final String projectName = module.substring(1, separator);
                            final String modulePath = module.substring(separator + 1);
                            final var editors = boundEditorDocuments(workspace);
                            if (!supportedEditorOverlays(workspace, editors))
                                return new DefinitionResult(DefinitionStatus.UNAVAILABLE);
                            final var revisions = editorSnapshot(workspace);
                            final var view = projectView(workspace, overlays(revisions));
                            final Runnable check = () -> checkViewerRequest(workspace, cancelled);
                            final var reader =
                                    new p.studio.app.compiler.CompilerProjectSourceReader(
                                            workspace.project);
                            final var targets = new ArrayList<DefinitionTarget>();
                            if (projectName.equals("core")) {
                                final var installed =
                                        new CompilerProjectBundledSources(workspace.project)
                                                .scan(cancelled);
                                for (final var root : installed.roots()) {
                                    if (root.family() != ProjectBundledSources.Family.CORE)
                                        continue;
                                    for (final var candidate : root.modules()) {
                                        if (!String.join("/", candidate.pathSegments())
                                                .equals(modulePath)) continue;
                                        for (final var source : candidate.sources()) {
                                            if (source.role() != ProjectBundledSources.Role.SOURCE)
                                                continue;
                                            final var request =
                                                    new ProjectSourceReader.InstalledSource(
                                                            source.id());
                                            addBehaviourTarget(
                                                    targets,
                                                    reader.read(request, cancelled),
                                                    request,
                                                    name,
                                                    view,
                                                    context,
                                                    check);
                                        }
                                    }
                                }
                            } else {
                                final var layout =
                                        p.studio.api.project.ProjectDependencyRoots
                                                .layoutForProject(context.projectRoot());
                                final var projects = new ArrayList<Path>();
                                projects.add(context.projectRoot());
                                projects.addAll(layout.dependencies());
                                for (final var projectRoot : projects) {
                                    check.run();
                                    final var admitted =
                                            p.studio.compiler.workspaces.ProjectSourceQuery
                                                    .inspectAll(projectRoot, check);
                                    if (admitted.observation().isEmpty()
                                            || !admitted.observation()
                                                    .orElseThrow()
                                                    .projectName()
                                                    .equals(projectName)) continue;
                                    final var roots =
                                            layout.sourceRoots()
                                                    .getOrDefault(
                                                            projectRoot,
                                                            List.of(projectRoot.resolve("src")));
                                    final var seen = new HashSet<Path>();
                                    for (final var target : admitted.targets())
                                        for (final var file : target.files()) {
                                            final var path = file.location().canonicalPath();
                                            if (!seen.add(path)
                                                    || !path.toString().endsWith(".pbs")
                                                    || roots.stream()
                                                            .noneMatch(root ->
                                                                    root.resolve(modulePath)
                                                                            .normalize()
                                                                            .equals(
                                                                                    path
                                                                                            .getParent())))
                                                continue;
                                            addBehaviourCandidate(
                                                    targets, reader, path, revisions, name, view,
                                                    context, cancelled, check);
                                        }
                                }
                            }
                            check.run();
                            if (!editors.equals(boundEditorDocuments(workspace))
                                    || !revisions.equals(editorSnapshot(workspace))) {
                                return new DefinitionResult(DefinitionStatus.STALE);
                            }
                            return targets.size() == 1
                                    ? new DefinitionResult(DefinitionStatus.FOUND, targets)
                                    : new DefinitionResult(DefinitionStatus.UNAVAILABLE);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<ProjectLanguageService.DocumentationSymbols>
                    documentationSymbols(Locale locale, BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            final var editors = boundEditorDocuments(workspace);
                            if (!supportedEditorOverlays(workspace, editors))
                                return new ProjectLanguageService.DocumentationSymbols(
                                        SymbolStatus.UNAVAILABLE);
                            final var revisions = editorSnapshot(workspace);
                            final Runnable check = () -> checkViewerRequest(workspace, cancelled);
                            final var installed =
                                    new CompilerProjectBundledSources(workspace.project)
                                            .scan(cancelled);
                            final var members =
                                    new ArrayList<CompilerLanguageServiceBridge.CatalogMember>();
                            for (final var root : installed.roots())
                                for (final var module : root.modules())
                                    for (final var source : module.sources()) {
                                        check.run();
                                        final var display = String.join("/", module.pathSegments());
                                        members.add(
                                                new CompilerLanguageServiceBridge.CatalogMember(
                                                        p.studio.compiler.models
                                                                .FrontendBundledSources.Family
                                                                .valueOf(root.family().name()),
                                                        module.pathSegments(),
                                                        source.name(),
                                                        source.id(),
                                                        display.isEmpty()
                                                                ? source.name()
                                                                : display + "/" + source.name()));
                                    }
                            final var view = projectView(workspace, overlays(revisions));
                            final var symbols =
                                    view.documentationSymbols(
                                            context,
                                            members,
                                            locale,
                                            workspace.project.stdlibVersion(),
                                            check);
                            check.run();
                            if (!editors.equals(boundEditorDocuments(workspace))
                                    || !revisions.equals(editorSnapshot(workspace)))
                                return new ProjectLanguageService.DocumentationSymbols(
                                        SymbolStatus.STALE);
                            if (symbols.isEmpty())
                                return new ProjectLanguageService.DocumentationSymbols(
                                        SymbolStatus.UNAVAILABLE);
                            final var result =
                                    new ArrayList<ProjectLanguageService.DocumentationSymbol>();
                            for (final var item : symbols.orElseThrow().symbols()) {
                                check.run();
                                final var symbol = item.symbol();
                                final SymbolSource source;
                                final String origin;
                                if (item.member() == null) {
                                    final var path = symbol.path();
                                    if (path.equals(context.projectRoot())
                                            || !path.startsWith(context.projectRoot())
                                            || !supportedOverlayText(symbol.text())) continue;
                                    final int bom = symbol.text().startsWith("\ufeff") ? 1 : 0;
                                    if (bom != 0 && revisions.containsKey(path.toUri().toString()))
                                        continue;
                                    source =
                                            new SymbolSource(
                                                    "local:" + path,
                                                    context.projectRoot()
                                                            .relativize(path)
                                                            .toString()
                                                            .replace(
                                                                    java.io.File.separatorChar,
                                                                    '/'),
                                                    solutionSource(path),
                                                    symbol.text(),
                                                    bom);
                                    origin = "project";
                                } else {
                                    final var member = item.member();
                                    source =
                                            new SymbolSource(
                                                    member.id(),
                                                    member.displayPath(),
                                                    new ProjectSourceReader.InstalledSource(
                                                            member.id()),
                                                    symbol.text(),
                                                    0);
                                    origin = member.family().name().toLowerCase(Locale.ROOT);
                                }
                                result.add(
                                        new ProjectLanguageService.DocumentationSymbol(
                                                symbol.name(),
                                                item.qualifiedName(),
                                                symbol.detail(),
                                                origin,
                                                item.markdown(),
                                                editorSymbol(symbol, source).target(),
                                                item.publicApi()));
                            }
                            final boolean partial =
                                    symbols.orElseThrow().partial()
                                            || installed.roots().stream()
                                                    .anyMatch(root ->
                                                            root.state()
                                                                    == ProjectBundledSources.State
                                                                            .UNAVAILABLE);
                            return revisions.equals(editorSnapshot(workspace))
                                            && editors.equals(boundEditorDocuments(workspace))
                                    ? new ProjectLanguageService.DocumentationSymbols(
                                            SymbolStatus.READY, result, partial)
                                    : new ProjectLanguageService.DocumentationSymbols(
                                            SymbolStatus.STALE);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<StructureResult> structureEditor(
                    ProjectDocuments.Document document, BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            final var capabilities = bridge.describeServer(context);
                            if (!capabilities.foldingRangesSupported()
                                    && !capabilities.documentLinksSupported()) {
                                return new StructureResult(StructureStatus.UNSUPPORTED);
                            }
                            final var editors = boundEditorDocuments(workspace);
                            final var status = structuralEditorStatus(workspace, document, editors);
                            if (status != StructureStatus.READY) return new StructureResult(status);
                            final var path = context.projectRoot().resolve(document.path());
                            final var view =
                                    projectView(
                                            workspace,
                                            overlays(editorSnapshot(workspace, editors)));
                            final Runnable check = () -> checkViewerRequest(workspace, cancelled);
                            final var structure =
                                    view.editorStructure(context, path, document.text(), check);
                            final var result =
                                    mapStructure(
                                            workspace,
                                            context,
                                            view,
                                            structure,
                                            capabilities,
                                            0,
                                            check);
                            return editors.equals(boundEditorDocuments(workspace))
                                    ? result
                                    : new StructureResult(StructureStatus.STALE);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<SelectionResult> selectionRangesEditor(
                    ProjectDocuments.Document document,
                    Position position,
                    BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            if (!bridge.describeServer(context).selectionRangesSupported()) {
                                return new SelectionResult(StructureStatus.UNSUPPORTED);
                            }
                            final var editors = boundEditorDocuments(workspace);
                            final var status = structuralEditorStatus(workspace, document, editors);
                            if (status != StructureStatus.READY) return new SelectionResult(status);
                            final var path = context.projectRoot().resolve(document.path());
                            final Runnable check = () -> checkViewerRequest(workspace, cancelled);
                            final var ranges =
                                    bridge.editorSelections(
                                            context,
                                            path,
                                            document.text(),
                                            compilerPosition(position, 0),
                                            check);
                            return editors.equals(boundEditorDocuments(workspace))
                                    ? new SelectionResult(
                                            StructureStatus.READY, mapRanges(ranges, 0))
                                    : new SelectionResult(StructureStatus.STALE);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<CallHierarchyResult> prepareCallHierarchyEditor(
                    ProjectDocuments.Document document,
                    Position position,
                    BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            if (!bridge.describeServer(context).callHierarchySupported()) {
                                return new CallHierarchyResult(StructureStatus.UNSUPPORTED);
                            }
                            final var editors = boundEditorDocuments(workspace);
                            final var status = structuralEditorStatus(workspace, document, editors);
                            if (status != StructureStatus.READY)
                                return new CallHierarchyResult(status);
                            final var path = context.projectRoot().resolve(document.path());
                            final var source =
                                    new SymbolSource(
                                            document.sourceId(),
                                            document.path(),
                                            solutionSource(path),
                                            document.text(),
                                            0);
                            return queryHierarchy(
                                    workspace,
                                    context,
                                    new CallOrigin(editors, document, null, source),
                                    compilerPosition(position, 0),
                                    null,
                                    false,
                                    cancelled);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<CallHierarchyResult> callHierarchy(
                    CallHierarchyItem item, CallDirection direction, BooleanSupplier cancelled) {
                if (item == null
                        || direction == null
                        || !(item.handle() instanceof OwnedCall owned)
                        || owned.workspace() != workspace
                        || !owned.target().equals(item.target())
                        || !owned.providerItem().name().equals(item.name())
                        || owned.providerItem().method() != item.method()) {
                    return CompletableFuture.completedFuture(
                            new CallHierarchyResult(StructureStatus.STALE));
                }
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () ->
                                queryHierarchy(
                                        workspace,
                                        context,
                                        owned.origin(),
                                        null,
                                        owned.providerItem(),
                                        direction == CallDirection.INCOMING,
                                        cancelled),
                        ignored -> {});
            }

            @Override
            public CompletionStage<RenamePreparation> prepareRenameEditor(
                    ProjectDocuments.Document document,
                    Position position,
                    BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            final var editors = boundEditorDocuments(workspace);
                            final var status =
                                    renameOriginStatus(workspace, context, document, editors);
                            if (status != RenameStatus.READY)
                                return failedRenamePreparation(status, renameMessage(status));
                            final var path = context.projectRoot().resolve(document.path());
                            final var view =
                                    projectView(
                                            workspace,
                                            overlays(editorSnapshot(workspace, editors)));
                            final var prepared =
                                    view.editorPrepareRename(
                                            context,
                                            path,
                                            document.text(),
                                            position.line(),
                                            position.character(),
                                            () -> checkViewerRequest(workspace, cancelled));
                            checkViewerRequest(workspace, cancelled);
                            if (!editors.equals(boundEditorDocuments(workspace))) {
                                return failedRenamePreparation(
                                        RenameStatus.STALE, renameMessage(RenameStatus.STALE));
                            }
                            if (!prepared.renameable()) {
                                return failedRenamePreparation(
                                        RenameStatus.REFUSED,
                                        "No renameable symbol at the caret. Resolve any project errors before renaming.");
                            }
                            final var range = prepared.placeholder().orElseThrow();
                            final var positions = new EditorOffsets(document.text(), false);
                            final var start =
                                    positions.offset(range.startLine(), range.startCharacter());
                            final var end = positions.offset(range.endLine(), range.endCharacter());
                            return new RenamePreparation(
                                    RenameStatus.READY,
                                    "",
                                    new Position(range.startLine(), range.startCharacter()),
                                    new Position(range.endLine(), range.endCharacter()),
                                    document.text().substring(start, end));
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<RenameResult> renameEditor(
                    ProjectDocuments.Document document,
                    Position position,
                    String newName,
                    BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            final var editors = boundEditorDocuments(workspace);
                            final var status =
                                    renameOriginStatus(workspace, context, document, editors);
                            if (status != RenameStatus.READY)
                                return failedRename(status, renameMessage(status));
                            if (newName == null || newName.length() > 4 * 1024 * 1024) {
                                return failedRename(
                                        RenameStatus.REFUSED,
                                        "The new name exceeds the source size limit");
                            }
                            final var observed =
                                    observeRename(
                                            workspace, context, editors, document, position,
                                            newName, cancelled);
                            if (!editors.equals(boundEditorDocuments(workspace))) {
                                return failedRename(
                                        RenameStatus.STALE, renameMessage(RenameStatus.STALE));
                            }
                            if (!observed.rename().applied()) {
                                final var refusal = observed.rename().message();
                                return failedRename(
                                        "unsupported".equals(refusal)
                                                ? RenameStatus.UNSUPPORTED
                                                : RenameStatus.REFUSED,
                                        refusal);
                            }
                            final var files =
                                    renameFiles(
                                            context.projectRoot(), editors, observed, cancelled);
                            if (files.isEmpty()) {
                                return failedRename(
                                        RenameStatus.REFUSED,
                                        "Rename includes an unavailable or protected source");
                            }
                            if (!validRenameResult(
                                    workspace, context, observed, files, cancelled)) {
                                return failedRename(
                                        RenameStatus.REFUSED,
                                        "The proposed rename could not be verified without errors");
                            }
                            if (!editors.equals(boundEditorDocuments(workspace))) {
                                return failedRename(
                                        RenameStatus.STALE, renameMessage(RenameStatus.STALE));
                            }
                            final ProjectDocuments.WorkspaceEditValidation validation =
                                    abandoned ->
                                            revalidateRename(
                                                    workspace, context, editors, document, position,
                                                    newName, observed, abandoned);
                            return new RenameResult(
                                    RenameStatus.READY,
                                    "",
                                    new ProjectDocuments.WorkspaceEdit(editors, files, validation));
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<AssetRelocation> relocateAsset(
                    int assetId, String newAddress, BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            var editors = boundEditorDocuments(workspace);
                            var openTexts = overlays(editorSnapshot(workspace, editors));
                            var disk =
                                    projectView(workspace, Map.of())
                                            .editorAssetRelocation(
                                                    context,
                                                    assetId,
                                                    newAddress,
                                                    () -> checkViewerRequest(workspace, cancelled));
                            var overlay =
                                    openTexts.isEmpty()
                                            ? disk
                                            : projectView(workspace, openTexts)
                                                    .editorAssetRelocation(
                                                            context,
                                                            assetId,
                                                            newAddress,
                                                            () ->
                                                                    checkViewerRequest(
                                                                            workspace, cancelled));
                            if (!overlay.rename().applied() || !disk.rename().applied())
                                return new AssetRelocation(
                                        RenameStatus.REFUSED,
                                        overlay.rename().message() + disk.rename().message(),
                                        null,
                                        List.of());
                            var overlayFiles =
                                    new ArrayList<>(
                                            overlay.rename().edits().isEmpty()
                                                    ? List.<ProjectDocuments.WorkspaceFileEdit>of()
                                                    : renameFiles(
                                                            context.projectRoot(),
                                                            editors,
                                                            overlay,
                                                            cancelled));
                            var savedFiles =
                                    disk.rename().edits().isEmpty()
                                            ? List.<ProjectDocuments.WorkspaceFileEdit>of()
                                            : renameFiles(
                                                    context.projectRoot(),
                                                    List.of(),
                                                    disk,
                                                    cancelled);
                            for (var editor : editors)
                                if (savedFiles.stream()
                                                .anyMatch(file -> file.path().equals(editor.path()))
                                        && overlayFiles.stream()
                                                .noneMatch(
                                                        file -> file.path().equals(editor.path())))
                                    overlayFiles.add(
                                            new ProjectDocuments.WorkspaceFileEdit(
                                                    editor.path(), editor.text(), List.of()));
                            if (!editors.equals(boundEditorDocuments(workspace)))
                                return new AssetRelocation(
                                        RenameStatus.STALE,
                                        "Editor changed while preparing the bank move",
                                        null,
                                        List.of());
                            ProjectDocuments.WorkspaceEditValidation validation =
                                    abandoned ->
                                            revalidateEditorWork(
                                                    workspace,
                                                    editors,
                                                    abandoned,
                                                    () -> {
                                                        var nextDisk =
                                                                projectView(workspace, Map.of())
                                                                        .editorAssetRelocation(
                                                                                context,
                                                                                assetId,
                                                                                newAddress,
                                                                                () ->
                                                                                        checkViewerRequest(
                                                                                                workspace,
                                                                                                abandoned));
                                                        if (!disk.equals(nextDisk)) return false;
                                                        var nextTexts =
                                                                overlays(
                                                                        editorSnapshot(
                                                                                workspace,
                                                                                editors));
                                                        return nextTexts.isEmpty()
                                                                ? overlay.equals(nextDisk)
                                                                : overlay.equals(
                                                                        projectView(
                                                                                        workspace,
                                                                                        nextTexts)
                                                                                .editorAssetRelocation(
                                                                                        context,
                                                                                        assetId,
                                                                                        newAddress,
                                                                                        () ->
                                                                                                checkViewerRequest(
                                                                                                        workspace,
                                                                                                        abandoned)));
                                                    });
                            return new AssetRelocation(
                                    RenameStatus.READY,
                                    "",
                                    new ProjectDocuments.WorkspaceEdit(
                                            editors, overlayFiles, savedFiles, validation),
                                    savedFiles);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<EditorCodeActions> codeActionsEditor(
                    ProjectDocuments.Document document,
                    ViewDiagnostic diagnostic,
                    EditorIndentationSetup indentation,
                    BooleanSupplier cancelled) {
                return submitViewerRequest(
                        workspace,
                        cancelled,
                        () -> {
                            if (workspace.editableDocuments == null
                                    || !document.bound()
                                    || !workspace
                                            .project
                                            .languageId()
                                            .equals(document.languageId())) {
                                return new EditorCodeActions(CodeActionStatus.UNSUPPORTED);
                            }
                            final var editors = boundEditorDocuments(workspace);
                            if (!editors.contains(document))
                                return new EditorCodeActions(CodeActionStatus.STALE);
                            if (diagnostic == null
                                    || diagnostic.start() == null
                                    || diagnostic.end() == null
                                    || diagnostic.severity() == null
                                    || diagnostic.code() == null
                                    || diagnostic.message() == null) {
                                return new EditorCodeActions(CodeActionStatus.UNAVAILABLE);
                            }
                            if (!supportedEditorOverlays(workspace, editors))
                                return new EditorCodeActions(CodeActionStatus.UNAVAILABLE);
                            final var observed =
                                    observeCodeActions(
                                            workspace,
                                            context,
                                            editors,
                                            document,
                                            diagnostic,
                                            indentation,
                                            cancelled);
                            if (!editors.equals(boundEditorDocuments(workspace))) {
                                return new EditorCodeActions(CodeActionStatus.STALE);
                            }
                            final var actions = new ArrayList<EditorCodeAction>();
                            for (final var identity : observed.actions()) {
                                final ProjectDocuments.WorkspaceEditValidation validation =
                                        abandoned ->
                                                revalidateEditorWork(
                                                        workspace,
                                                        editors,
                                                        abandoned,
                                                        () -> {
                                                            final var current =
                                                                    observeCodeActions(
                                                                            workspace,
                                                                            context,
                                                                            editors,
                                                                            document,
                                                                            diagnostic,
                                                                            indentation,
                                                                            abandoned);
                                                            return Objects.equals(
                                                                            observed.inputs(),
                                                                            current.inputs())
                                                                    && current.actions()
                                                                            .contains(identity);
                                                        });
                                actions.add(
                                        new EditorCodeAction(
                                                identity.id(),
                                                identity.title(),
                                                new ProjectDocuments.WorkspaceEdit(
                                                        editors,
                                                        List.of(identity.file()),
                                                        validation)));
                            }
                            return new EditorCodeActions(observed.status(), actions);
                        },
                        ignored -> {});
            }

            @Override
            public CompletionStage<Optional<SignatureHelp>> signatureHelpEditor(
                    ProjectDocuments.Document document,
                    Position caret,
                    Set<String> triggers,
                    BooleanSupplier cancelled) {
                final var committed = Set.copyOf(triggers);
                return submitEditorRequest(
                        workspace,
                        context,
                        document,
                        cancelled,
                        Optional.empty(),
                        description ->
                                description.signatureHelpSupported()
                                        && (committed.isEmpty()
                                                || !Collections.disjoint(
                                                        committed,
                                                        description
                                                                .signatureHelpTriggerCharacters())),
                        (editorBridge, uri) -> {
                            final var result =
                                    editorBridge.editorSignatureHelp(
                                            context,
                                            uri,
                                            document.text(),
                                            caret.line(),
                                            caret.character());
                            if (result.signatures().isEmpty()) return Optional.empty();
                            final var signatures =
                                    result.signatures().stream()
                                            .map(signature ->
                                                    new Signature(
                                                            signature.label(),
                                                            signature.parameters()))
                                            .toList();
                            return Optional.of(
                                    new SignatureHelp(
                                            signatures,
                                            result.activeSignature(),
                                            result.activeParameter()));
                        });
            }

            @Override
            public void closeDocument(String uri) {
                if (workspace.editableDocuments == null) {
                    try (var lease = workspace.editing.get()) {
                        workspace.editorVersions.remove(uri);
                    }
                }
            }

            @Override
            public CompletionStage<Result> query(Request request) {
                var response = new CompletableFuture<ProjectLanguageService.Result>();
                if (workspace.closing) {
                    response.completeExceptionally(
                            new IllegalStateException("Project language service is closing"));
                    return response;
                }
                var document = request.document();
                if (document != null && workspace.editableDocuments == null) {
                    try {
                        if (!Objects.equals(
                                workspace.editorVersions.get(document.uri()), document)) {
                            if (workspace.editing == null)
                                throw new IllegalStateException("Editor admission is not bound");
                            try (var lease = workspace.editing.get()) {
                                Path path =
                                        Path.of(java.net.URI.create(document.uri())).toRealPath();
                                if (!path.startsWith(key(project.rootPath())))
                                    throw new IllegalArgumentException(
                                            "Overlay is outside the project");
                                if (document.text()
                                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                                                .length
                                        > 4 * 1024 * 1024)
                                    throw new IllegalArgumentException(
                                            "Editor document exceeds 4 MiB");
                                var prior =
                                        workspace.editorVersions.compute(
                                                document.uri(),
                                                (uri, value) ->
                                                        value == null
                                                                        || document.version()
                                                                                > value.version()
                                                                ? document
                                                                : value);
                                if (!prior.equals(document))
                                    throw new IllegalArgumentException(
                                            "Obsolete or conflicting editor document version");
                            }
                        }
                    } catch (Exception failure) {
                        return CompletableFuture.failedFuture(failure);
                    }
                }
                var snapshot = editorSnapshot(workspace);
                if (document != null && !document.equals(snapshot.get(document.uri()))) {
                    return CompletableFuture.failedFuture(
                            new IllegalArgumentException(
                                    "Editor document revision is unavailable"));
                }
                var overlays = overlays(snapshot);
                workspace.pending.add(response);
                response.whenComplete((v, f) -> workspace.pending.remove(response));
                try {
                    var work =
                            workspace.requests.submit(() -> {
                                try {
                                    if (workspace.closing || response.isCancelled())
                                        throw new CancellationException(
                                                "Project language request cancelled");
                                    var value =
                                            queries.queryEditor(
                                                    workspace.editor, request, overlays);
                                    if (workspace.closing
                                            || projects.get(key(project.rootPath())) != workspace
                                            || !editorSnapshot(workspace).equals(snapshot))
                                        throw new AutomationException(
                                                AutomationFailure.Code
                                                        .LANGUAGE_QUERY_REVISION_MISMATCH,
                                                "Editor revision was superseded");
                                    response.complete(new ProjectLanguageService.Result(value));
                                } catch (Throwable failure) {
                                    response.completeExceptionally(failure);
                                }
                            });
                    response.whenComplete((v, f) -> {
                        if (response.isCancelled()) work.cancel(true);
                    });
                } catch (RejectedExecutionException full) {
                    response.completeExceptionally(
                            new IllegalStateException(
                                    "Project language queue is full or closing", full));
                }
                return response;
            }
        };
    }

    @Override
    public void bindEditorDocuments(
            ProjectReference project, Supplier<List<ProjectDocuments.Document>> documents) {
        final var workspace = require(context(project));
        workspace.editableDocuments = Objects.requireNonNull(documents);
    }

    private static List<ProjectDocuments.Document> liveEditors(Workspace workspace) {
        return workspace.editableDocuments.get().stream()
                .filter(ProjectDocuments.Document::bound)
                .map(editor ->
                        new ProjectDocuments.Document(
                                editor.id(),
                                editor.path(),
                                editor.languageId(),
                                editor.binding(),
                                editor.revision(),
                                editor.text(),
                                false,
                                editor.available()))
                .toList();
    }

    private static List<ProjectDocuments.Document> boundEditorDocuments(Workspace workspace) {
        final var documents = workspace.editableDocuments;
        return documents == null
                ? List.of()
                : documents.get().stream().filter(ProjectDocuments.Document::bound).toList();
    }

    private RenameStatus renameOriginStatus(
            Workspace workspace,
            LspProjectContext context,
            ProjectDocuments.Document document,
            List<ProjectDocuments.Document> editors) {
        if (workspace.editableDocuments == null
                || !bridge.describeServer(context).renameSupported()) {
            return RenameStatus.UNSUPPORTED;
        }
        if (!document.bound()) return RenameStatus.REFUSED;
        if (!workspace.project.languageId().equals(document.languageId()))
            return RenameStatus.UNSUPPORTED;
        if (!editors.contains(document)) return RenameStatus.STALE;
        return supportedEditorOverlays(workspace, editors)
                ? RenameStatus.READY
                : RenameStatus.UNAVAILABLE;
    }

    private static boolean supportedEditorOverlays(
            Workspace workspace, List<ProjectDocuments.Document> editors) {
        return editors.stream()
                .noneMatch(editor ->
                        workspace.project.languageId().equals(editor.languageId())
                                && (!editor.available() || !supportedOverlayText(editor.text())));
    }

    private static String renameMessage(RenameStatus status) {
        return switch (status) {
            case REFUSED -> "Save the document as a project source before renaming";
            case STALE -> "The editor workspace changed during rename";
            case UNSUPPORTED -> "Rename is unavailable for this language";
            case UNAVAILABLE -> "The editor workspace cannot be analyzed for rename";
            case READY -> "";
        };
    }

    private static RenamePreparation failedRenamePreparation(RenameStatus status, String message) {
        return new RenamePreparation(status, message, null, null, "");
    }

    private static RenameResult failedRename(RenameStatus status, String message) {
        return new RenameResult(status, message, null);
    }

    private CompilerLanguageServiceBridge.ObservedRename observeRename(
            Workspace workspace,
            LspProjectContext context,
            List<ProjectDocuments.Document> editors,
            ProjectDocuments.Document document,
            Position position,
            String newName,
            BooleanSupplier cancelled) {
        final var path = context.projectRoot().resolve(document.path());
        final var view = projectView(workspace, overlays(editorSnapshot(workspace, editors)));
        return view.editorRename(
                context,
                path,
                document.text(),
                position.line(),
                position.character(),
                newName,
                () -> checkViewerRequest(workspace, cancelled));
    }

    private boolean validRenameResult(
            Workspace workspace,
            LspProjectContext context,
            CompilerLanguageServiceBridge.ObservedRename observed,
            List<ProjectDocuments.WorkspaceFileEdit> files,
            BooleanSupplier cancelled) {
        final var replacements = new LinkedHashMap<Path, String>();
        long utf8Bytes = 0;
        try {
            for (final var file : files) {
                checkViewerRequest(workspace, cancelled);
                final var replacement =
                        SourceText.applyEditorReplacements(file.text(), file.edits(), cancelled);
                if (!supportedOverlayText(replacement)) return false;
                utf8Bytes += replacement.getBytes(StandardCharsets.UTF_8).length;
                if (utf8Bytes > 32L * 1024 * 1024) return false;
                replacements.put(context.projectRoot().resolve(file.path()), replacement);
            }
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        final var captured = new HashMap<Path, String>();
        for (final var source : observed.inputs().sources()) {
            if ("source".equals(source.kind())) captured.put(Path.of(source.path()), source.text());
        }
        final var candidate = bridge.withOverlays(captured, observed.inputs().composition());
        return candidate.editorRenameResultValid(
                context, replacements, () -> checkViewerRequest(workspace, cancelled));
    }

    record CodeActionIdentity(
            String kind,
            String title,
            ViewDiagnostic diagnostic,
            ProjectDocuments.WorkspaceFileEdit file) {
        String id() {
            final var edit = file.edits().getFirst();
            final var key =
                    List.of(
                            file.path(),
                            Integer.toString(edit.start()),
                            Integer.toString(edit.end()),
                            edit.newText(),
                            diagnostic.toString(),
                            title);
            final var encoded =
                    String.join(String.valueOf((char) 0), key).getBytes(StandardCharsets.UTF_8);
            return kind + ":" + diagnostic.code() + ":" + UUID.nameUUIDFromBytes(encoded);
        }
    }

    private record CodeActionObservation(
            CodeActionStatus status,
            List<CodeActionIdentity> actions,
            CompilerLanguageServiceBridge.EditorInputs inputs) {
        CodeActionObservation(CodeActionStatus status) {
            this(status, List.of(), null);
        }
    }

    private CodeActionObservation observeCodeActions(
            Workspace workspace,
            LspProjectContext context,
            List<ProjectDocuments.Document> editors,
            ProjectDocuments.Document document,
            ViewDiagnostic diagnostic,
            EditorIndentationSetup indentation,
            BooleanSupplier cancelled) {
        final Runnable checkCancelled = () -> checkViewerRequest(workspace, cancelled);
        checkCancelled.run();
        final var path =
                context.projectRoot().resolve(document.path()).toAbsolutePath().normalize();
        if (diagnostic.severity() == Severity.WARNING) {
            final var layout =
                    bridge.prepareDocumentLayout(context, document.text(), checkCancelled);
            if (layout.isPresent()) {
                final var rules = layout.orElseThrow();
                final var warnings =
                        new LayoutDecisions(rules).warnings(indentation, 512, cancelled);
                if (warnings.contains(diagnostic)) {
                    if (!indentation.equals(
                            editorSetup.load(workspace.project).editorIndentation())) {
                        return new CodeActionObservation(CodeActionStatus.STALE);
                    }
                    final var owner =
                            projectView(workspace, overlays(editorSnapshot(workspace, editors)))
                                    .currentSource(context, path);
                    checkCancelled.run();
                    if (owner.isEmpty()
                            || owner.orElseThrow().readOnly()
                            || !owner.orElseThrow().text().equals(document.text())) {
                        return new CodeActionObservation(CodeActionStatus.UNAVAILABLE);
                    }
                    final var formatted =
                            rules.format(frontendIndentation(indentation), checkCancelled)
                                    .filter(InProcessLanguageWorkspace::supportedOverlayText)
                                    .filter(text -> !text.equals(document.text()));
                    if (formatted.isEmpty())
                        return new CodeActionObservation(CodeActionStatus.AVAILABLE);
                    final var file =
                            new ProjectDocuments.WorkspaceFileEdit(
                                    document.path(),
                                    document.text(),
                                    List.of(
                                            new ProjectDocuments.WorkspaceTextEdit(
                                                    0,
                                                    document.text().length(),
                                                    formatted.orElseThrow())));
                    final var action =
                            new CodeActionIdentity(
                                    "layout",
                                    "Format document using project settings",
                                    diagnostic,
                                    file);
                    return new CodeActionObservation(
                            CodeActionStatus.AVAILABLE, List.of(action), null);
                }
            }
        }
        if (!bridge.describeServer(context).codeActionsSupported()) {
            return new CodeActionObservation(CodeActionStatus.UNSUPPORTED);
        }
        final var severity =
                switch (diagnostic.severity()) {
                    case ERROR -> BaselineIssueSeverity.ERROR;
                    case WARNING -> BaselineIssueSeverity.WARNING;
                    case INFO -> BaselineIssueSeverity.INFORMATION;
                    case HINT -> null;
                };
        if (severity == null) return new CodeActionObservation(CodeActionStatus.AVAILABLE);
        final var range =
                new BaselineCodeActionDiagnostic(
                        diagnostic.code(),
                        diagnostic.start().line(),
                        diagnostic.start().character(),
                        diagnostic.end().line(),
                        diagnostic.end().character());
        final var issue =
                new CompilerLanguageServiceBridge.EditorDiagnostic(
                        range, severity, diagnostic.message());
        final var view = projectView(workspace, overlays(editorSnapshot(workspace, editors)));
        final var result =
                view.editorCodeActions(context, path, document.text(), issue, checkCancelled);
        if (result.isEmpty()) return new CodeActionObservation(CodeActionStatus.UNAVAILABLE);
        final var observed = result.orElseThrow();
        if (!observed.currentDiagnostic()) return new CodeActionObservation(CodeActionStatus.STALE);
        if (observed.actions().isEmpty())
            return new CodeActionObservation(CodeActionStatus.AVAILABLE);
        final var target =
                observed.inputs().sources().stream()
                        .filter(source -> Path.of(source.path()).equals(path))
                        .toList();
        if (target.isEmpty()
                || target.stream()
                        .anyMatch(source ->
                                source.projectId() != observed.inputs().mainProjectId()
                                        || !"source".equals(source.kind())
                                        || !source.text().equals(document.text()))) {
            return new CodeActionObservation(CodeActionStatus.UNAVAILABLE);
        }
        final var actions =
                compilerCodeActionIdentities(
                        document, diagnostic, observed.actions(), cancelled, checkCancelled);
        return new CodeActionObservation(CodeActionStatus.AVAILABLE, actions, observed.inputs());
    }

    static List<CodeActionIdentity> compilerCodeActionIdentities(
            ProjectDocuments.Document document,
            ViewDiagnostic diagnostic,
            List<BaselineCodeAction> actions,
            BooleanSupplier cancelled,
            Runnable checkCancelled) {
        final var edits = new LinkedHashSet<CodeActionIdentity>();
        final var offsets = new EditorOffsets(document.text(), false);
        for (final var action : actions) {
            checkCancelled.run();
            final var replacement =
                    new ProjectDocuments.WorkspaceTextEdit(
                            offsets.offset(action.startLine(), action.startCharacter()),
                            offsets.offset(action.endLine(), action.endCharacter()),
                            action.newText());
            final var file =
                    new ProjectDocuments.WorkspaceFileEdit(
                            document.path(), document.text(), List.of(replacement));
            try {
                final var updated =
                        SourceText.applyEditorReplacements(file.text(), file.edits(), cancelled);
                if (!supportedOverlayText(updated)) continue;
            } catch (IllegalArgumentException unsafe) {
                continue;
            }
            edits.add(new CodeActionIdentity("compiler", action.title(), diagnostic, file));
        }
        return List.copyOf(edits);
    }

    /**
     * Repeats analysis through the same bounded admission, including discovery of new compiler
     * inputs.
     */
    private boolean revalidateRename(
            Workspace workspace,
            LspProjectContext context,
            List<ProjectDocuments.Document> editors,
            ProjectDocuments.Document document,
            Position position,
            String newName,
            CompilerLanguageServiceBridge.ObservedRename original,
            BooleanSupplier cancelled) {
        return revalidateEditorWork(
                workspace,
                editors,
                cancelled,
                () ->
                        original.equals(
                                observeRename(
                                        workspace, context, editors, document, position, newName,
                                        cancelled)));
    }

    private boolean revalidateEditorWork(
            Workspace workspace,
            List<ProjectDocuments.Document> editors,
            BooleanSupplier cancelled,
            Callable<Boolean> verify) {
        final var future =
                submitViewerRequest(
                                workspace,
                                cancelled,
                                () ->
                                        editors.equals(boundEditorDocuments(workspace))
                                                && verify.call()
                                                && editors.equals(boundEditorDocuments(workspace)),
                                ignored -> {})
                        .toCompletableFuture();
        try {
            while (true) {
                checkViewerRequest(workspace, cancelled);
                try {
                    return future.get(100, TimeUnit.MILLISECONDS);
                } catch (TimeoutException pending) {
                    // Observe the calling document operation's cancellation while analysis runs.
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch (ExecutionException unavailable) {
            return false;
        } finally {
            if (!future.isDone()) future.cancel(true);
        }
    }

    private static List<ProjectDocuments.WorkspaceFileEdit> renameFiles(
            Path projectRoot,
            List<ProjectDocuments.Document> editors,
            CompilerLanguageServiceBridge.ObservedRename observed,
            BooleanSupplier cancelled) {
        final var root = projectRoot.toAbsolutePath().normalize();
        final var openPaths = new HashSet<Path>();
        editors.forEach(editor -> openPaths.add(root.resolve(editor.path())));
        final var sources = new HashMap<Path, ConsumedSources.Source>();
        final var protectedPaths = new HashSet<Path>();
        for (final var source : observed.inputs().sources()) {
            final var path = Path.of(source.path()).toAbsolutePath().normalize();
            if (source.projectId() == observed.inputs().mainProjectId()
                    && "source".equals(source.kind())) {
                sources.put(path, source);
            } else {
                protectedPaths.add(path);
            }
        }
        final var grouped = new LinkedHashMap<Path, List<BaselineRenameEdit>>();
        for (final var edit : observed.rename().edits()) {
            final var path = Path.of(URI.create(edit.uri()));
            if (!path.startsWith(root)
                    || protectedPaths.contains(path)
                    || !sources.containsKey(path)) return List.of();
            grouped.computeIfAbsent(path, ignored -> new ArrayList<>()).add(edit);
        }
        final var files = new ArrayList<ProjectDocuments.WorkspaceFileEdit>();
        for (final var entry : grouped.entrySet()) {
            if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
                throw new CancellationException();
            final var path = entry.getKey();
            final var raw = sources.get(path).text();
            final var offsets = new EditorOffsets(raw, !openPaths.contains(path));
            final var edits =
                    entry.getValue().stream()
                            .map(edit ->
                                    new ProjectDocuments.WorkspaceTextEdit(
                                            offsets.offset(edit.startLine(), edit.startCharacter()),
                                            offsets.offset(edit.endLine(), edit.endCharacter()),
                                            edit.newText()))
                            .toList();
            files.add(
                    new ProjectDocuments.WorkspaceFileEdit(
                            root.relativize(path).toString(), offsets.text, edits));
        }
        return List.copyOf(files);
    }

    /** Raw LSP line/column positions projected onto LF, BOM-free disk viewer text. */
    private static final class EditorOffsets {
        final String text;
        final int bom;
        final List<Integer> lines = new ArrayList<>();

        EditorOffsets(String raw, boolean stripBom) {
            bom = stripBom && raw.startsWith("\ufeff") ? 1 : 0;
            text = raw.substring(bom).replace("\r\n", "\n").replace('\r', '\n');
            lines.add(0);
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) == '\n') lines.add(i + 1);
            }
        }

        int offset(int line, int character) {
            return lines.get(line) + character - (line == 0 ? bom : 0);
        }
    }

    private record LayoutDecisions(FrontendDocumentLayout.Snapshot layout)
            implements ProjectLanguageService.EditorLayout {
        @Override
        public java.util.OptionalInt afterOpening(int offset) {
            return layout.afterOpening(offset);
        }

        @Override
        public java.util.OptionalInt beforeClosing(int offset, String character) {
            return layout.beforeClosing(offset, character);
        }

        @Override
        public java.util.OptionalInt afterInsertingOpening(int offset, String character) {
            return layout.afterInsertingOpening(offset, character);
        }

        @Override
        public List<ViewDiagnostic> warnings(
                EditorIndentationSetup indentation, int limit, BooleanSupplier cancelled) {
            Runnable checkCancelled =
                    () -> {
                        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
                            throw new CancellationException();
                    };
            return layout.warnings(frontendIndentation(indentation), limit, checkCancelled).stream()
                    .map(warning ->
                            new ViewDiagnostic(
                                    new Position(warning.line(), warning.startColumn()),
                                    new Position(warning.line(), warning.endColumn()),
                                    Severity.WARNING,
                                    warning.code(),
                                    warning.message()))
                    .toList();
        }
    }

    private static FrontendDocumentLayout.Indentation frontendIndentation(
            EditorIndentationSetup setup) {
        return new FrontendDocumentLayout.Indentation(setup.usesTabs(), setup.width());
    }

    private static boolean currentLayoutDocument(
            Workspace workspace, ProjectDocuments.Document document) {
        var documents = workspace.editableDocuments;
        // Unnamed buffers keep their plain-text identity until Save As supplies a path.
        // Layout uses the owning project's configured provider for those buffers.
        return documents != null
                && document.available()
                && (!document.bound()
                        || workspace.project.languageId().equals(document.languageId()))
                && documents.get().stream().anyMatch(value -> sameEditorRevision(value, document));
    }

    private static boolean sameEditorRevision(
            ProjectDocuments.Document one, ProjectDocuments.Document other) {
        return one.available()
                && one.id().equals(other.id())
                && Objects.equals(one.path(), other.path())
                && one.languageId().equals(other.languageId())
                && one.binding().equals(other.binding())
                && one.revision() == other.revision()
                && one.text().equals(other.text());
    }

    private static Map<String, ProjectLanguageService.Document> editorSnapshot(
            Workspace workspace) {
        return workspace.editableDocuments == null
                ? Map.copyOf(workspace.editorVersions)
                : editorSnapshot(workspace, liveEditors(workspace));
    }

    private static Map<String, ProjectLanguageService.Document> editorSnapshot(
            Workspace workspace, List<ProjectDocuments.Document> editors) {
        final var result = new HashMap<String, ProjectLanguageService.Document>();
        for (final var document : editors) {
            if (!document.available()
                    || !document.languageId().equals(workspace.project.languageId())
                    || !supportedOverlayText(document.text())) continue;
            final var path = workspace.editor.projectRoot().resolve(document.path());
            final var uri = path.toUri().toString();
            result.put(
                    uri,
                    new ProjectLanguageService.Document(uri, document.revision(), document.text()));
        }
        return Map.copyOf(result);
    }

    private static boolean supportedOverlayText(String text) {
        final int maxBytes = 4 * 1024 * 1024;
        return text.length() <= maxBytes
                && StandardCharsets.UTF_8.newEncoder().canEncode(text)
                && text.getBytes(StandardCharsets.UTF_8).length <= maxBytes;
    }

    private static Map<Path, String> overlays(
            Map<String, ProjectLanguageService.Document> documents) {
        final var result = new HashMap<Path, String>();
        documents
                .values()
                .forEach(document ->
                        result.put(Path.of(URI.create(document.uri())), document.text()));
        return result;
    }

    private <T> CompletionStage<T> submitEditorRequest(
            Workspace workspace,
            LspProjectContext context,
            ProjectDocuments.Document document,
            BooleanSupplier cancelled,
            T unavailable,
            Predicate<BaselineServerDescription> supported,
            BiFunction<CompilerLanguageServiceBridge, String, T> operation) {
        if (workspace.editableDocuments == null || !document.available())
            return CompletableFuture.completedFuture(unavailable);
        return submitViewerRequest(
                workspace,
                cancelled,
                () -> {
                    final var editors = liveEditors(workspace);
                    if (!workspace.project.languageId().equals(document.languageId())
                            || editors.stream()
                                    .noneMatch(value -> sameEditorRevision(value, document))
                            || !supportedOverlayText(document.text())) return unavailable;
                    if (!supported.test(bridge.describeServer(context))) return unavailable;
                    final BooleanSupplier invalid =
                            () ->
                                    cancelled.getAsBoolean()
                                            || !editors.equals(liveEditors(workspace));
                    final var uri =
                            workspace
                                    .editor
                                    .projectRoot()
                                    .resolve(document.path())
                                    .toUri()
                                    .toString();
                    final var editorBridge =
                            projectView(workspace, overlays(editorSnapshot(workspace, editors)));
                    checkViewerRequest(workspace, invalid);
                    final var result = operation.apply(editorBridge, uri);
                    checkViewerRequest(workspace, invalid);
                    return result;
                },
                ignored -> {});
    }

    private <T> CompletionStage<T> submitViewerRequest(
            Workspace workspace,
            BooleanSupplier cancelled,
            Callable<T> operation,
            Consumer<T> discard) {
        final var response = new CompletableFuture<T>();
        workspace.pending.add(response);
        response.whenComplete((value, error) -> workspace.pending.remove(response));
        try {
            final var work =
                    workspace.requests.submit(() -> {
                        try {
                            checkViewerRequest(workspace, cancelled);
                            if (!workspace.admission.tryAcquire(10, TimeUnit.SECONDS)) {
                                throw new TimeoutException("Language admission budget expired");
                            }
                            try {
                                checkViewerRequest(workspace, cancelled);
                                final T value = operation.call();
                                if (workspace.closing
                                        || cancelled.getAsBoolean()
                                        || !response.complete(value)) {
                                    discard.accept(value);
                                    response.cancel(false);
                                }
                            } finally {
                                workspace.admission.release();
                            }
                        } catch (Throwable failure) {
                            response.completeExceptionally(failure);
                        }
                    });
            response.whenComplete((value, error) -> {
                if (response.isCancelled()) {
                    work.cancel(true);
                    if (work instanceof Runnable queued) workspace.requests.remove(queued);
                }
            });
        } catch (RejectedExecutionException fullOrClosing) {
            response.completeExceptionally(
                    new IllegalStateException(
                            "Project language queue is full or closing", fullOrClosing));
        }
        return response;
    }

    private static void checkViewerRequest(Workspace workspace, BooleanSupplier cancelled) {
        if (workspace.closing
                || cancelled.getAsBoolean()
                || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Project source view is closed or cancelled");
        }
    }

    private CompilerLanguageServiceBridge projectView(
            Workspace workspace, Map<Path, String> overlays) {
        final var composition =
                ScenePlayCompositionFiles.forPlay(
                        workspace.editor.projectRoot(), workspace.project.languageId());
        return bridge.withOverlays(overlays, composition.orElse(null));
    }

    private static StructureStatus structuralEditorStatus(
            Workspace workspace,
            ProjectDocuments.Document document,
            List<ProjectDocuments.Document> editors) {
        if (workspace.editableDocuments == null
                || !document.bound()
                || !workspace.project.languageId().equals(document.languageId()))
            return StructureStatus.UNSUPPORTED;
        if (!editors.contains(document)) return StructureStatus.STALE;
        if (!supportedEditorOverlays(workspace, editors) || document.text().startsWith("\ufeff")) {
            return StructureStatus.UNAVAILABLE;
        }
        return StructureStatus.READY;
    }

    private static DocumentPosition compilerPosition(Position position, int bom) {
        return new DocumentPosition(
                position.line(), position.character() + (position.line() == 0 ? bom : 0));
    }

    private static SourceRange mapRange(CompilerLanguageServiceBridge.ExactRange range, int bom) {
        return new SourceRange(
                SourceTokenPresentation.position(
                        range.start().line(), range.start().character(), bom),
                SourceTokenPresentation.position(range.end().line(), range.end().character(), bom));
    }

    private static List<SourceRange> mapRanges(
            List<CompilerLanguageServiceBridge.ExactRange> ranges, int bom) {
        return ranges.stream().map(range -> mapRange(range, bom)).toList();
    }

    private StructureResult mapStructure(
            Workspace workspace,
            LspProjectContext context,
            CompilerLanguageServiceBridge view,
            CompilerLanguageServiceBridge.ExactStructure structure,
            BaselineServerDescription capabilities,
            int bom,
            Runnable check) {
        final var links = new ArrayList<EditorDocumentLink>();
        for (final var link : structure.links()) {
            check.run();
            final var targets =
                    navigationTargets(
                            workspace,
                            context,
                            view,
                            Optional.of(
                                    new CompilerLanguageServiceBridge.NavigationTargets(
                                            false, true, List.of(link.target()))),
                            check);
            targets.targets()
                    .forEach(target ->
                            links.add(new EditorDocumentLink(mapRange(link.range(), bom), target)));
        }
        return new StructureResult(
                StructureStatus.READY,
                mapRanges(structure.folds(), bom),
                links,
                capabilities.foldingRangesSupported(),
                capabilities.documentLinksSupported());
    }

    private record CallOrigin(
            List<ProjectDocuments.Document> editors,
            ProjectDocuments.Document revision,
            Viewer viewer,
            SymbolSource source) {}

    private record OwnedCall(
            Workspace workspace,
            CallOrigin origin,
            FrontendCallHierarchyItem providerItem,
            DefinitionTarget target)
            implements CallHierarchyHandle {}

    private CallHierarchyResult queryHierarchy(
            Workspace workspace,
            LspProjectContext context,
            CallOrigin origin,
            DocumentPosition position,
            FrontendCallHierarchyItem item,
            boolean incoming,
            BooleanSupplier cancelled) {
        final Runnable check = () -> checkViewerRequest(workspace, cancelled);
        check.run();
        if (!origin.editors().equals(boundEditorDocuments(workspace))) {
            return new CallHierarchyResult(StructureStatus.STALE);
        }
        final var view =
                projectView(workspace, overlays(editorSnapshot(workspace, origin.editors())));
        final List<CompilerLanguageServiceBridge.ExactCall> calls;
        if (origin.viewer() == null) {
            final var revision = origin.revision();
            final var path = context.projectRoot().resolve(revision.path());
            final var result =
                    view.editorCalls(
                            context, path, revision.text(), position, item, incoming, check);
            if (result.isEmpty()) return new CallHierarchyResult(StructureStatus.UNAVAILABLE);
            calls = result.orElseThrow();
        } else {
            final var viewer = origin.viewer();
            final var exact = viewer.currentSource(cancelled);
            if (exact.isEmpty()) return new CallHierarchyResult(StructureStatus.STALE);
            calls = view.sourceCalls(context, exact.orElseThrow(), position, item, incoming, check);
            if (viewer.source.get() == null) return new CallHierarchyResult(StructureStatus.STALE);
        }
        check.run();
        if (!origin.editors().equals(boundEditorDocuments(workspace))) {
            return new CallHierarchyResult(StructureStatus.STALE);
        }
        return new CallHierarchyResult(StructureStatus.READY, mapCalls(workspace, origin, calls));
    }

    private static List<CallHierarchyItem> mapCalls(
            Workspace workspace,
            CallOrigin origin,
            List<CompilerLanguageServiceBridge.ExactCall> calls) {
        final var grouped = new LinkedHashMap<OwnedCall, LinkedHashSet<DefinitionTarget>>();
        for (final var call : calls) {
            final var target = symbolTarget(origin.source(), call.range());
            final var owned = new OwnedCall(workspace, origin, call.item(), target);
            final var sites = grouped.computeIfAbsent(owned, ignored -> new LinkedHashSet<>());
            if (call.site() != null) sites.add(symbolTarget(origin.source(), call.site()));
        }
        return grouped.entrySet().stream()
                .map(entry -> {
                    final var owned = entry.getKey();
                    return new CallHierarchyItem(
                            owned.providerItem().name(),
                            owned.providerItem().method(),
                            owned.target(),
                            owned,
                            List.copyOf(entry.getValue()));
                })
                .toList();
    }

    private static DefinitionTarget symbolTarget(
            SymbolSource source, CompilerLanguageServiceBridge.ExactRange range) {
        final var mapped = mapRange(range, source.bom());
        return new DefinitionTarget(
                source.id(),
                source.path(),
                source.request(),
                source.text(),
                mapped.start(),
                mapped.end());
    }

    private record SymbolSource(
            String id, String path, ProjectSourceReader.Request request, String text, int bom) {}

    private static void addBehaviourCandidate(
            List<DefinitionTarget> targets,
            p.studio.app.compiler.CompilerProjectSourceReader reader,
            Path path,
            Map<String, ProjectLanguageService.Document> revisions,
            String name,
            CompilerLanguageServiceBridge view,
            LspProjectContext context,
            BooleanSupplier cancelled,
            Runnable check) {
        final var request = solutionSource(path);
        final var observed = reader.read(request, cancelled);
        if (observed instanceof ProjectSourceReader.Snapshot snapshot
                && revisions.containsKey(path.toUri().toString())) {
            final var overlay = revisions.get(path.toUri().toString());
            addBehaviourTarget(
                    targets,
                    new SymbolSource(snapshot.id(), snapshot.path(), request, overlay.text(), 0),
                    name,
                    view,
                    context,
                    check);
        } else {
            addBehaviourTarget(targets, observed, request, name, view, context, check);
        }
    }

    private static void addBehaviourTarget(
            List<DefinitionTarget> targets,
            ProjectSourceReader.Result result,
            ProjectSourceReader.Request request,
            String name,
            CompilerLanguageServiceBridge view,
            LspProjectContext context,
            Runnable check) {
        if (!(result instanceof ProjectSourceReader.Snapshot snapshot)) return;
        final int before = targets.size();
        addBehaviourTarget(
                targets,
                new SymbolSource(snapshot.id(), snapshot.path(), request, snapshot.text(), 0),
                name,
                view,
                context,
                check);
        if (snapshot.format().utf8Bom()) {
            for (int i = before; i < targets.size(); i++) {
                final var target = targets.get(i);
                targets.set(
                        i,
                        new DefinitionTarget(
                                target.id(),
                                target.path(),
                                target.request(),
                                "\ufeff" + target.text(),
                                target.start(),
                                target.end()));
            }
        }
    }

    private static void addBehaviourTarget(
            List<DefinitionTarget> targets,
            SymbolSource source,
            String name,
            CompilerLanguageServiceBridge view,
            LspProjectContext context,
            Runnable check) {
        if (!supportedOverlayText(source.text())) return;
        for (final var symbol :
                view.standaloneSymbols(context, Path.of(source.path()), source.text(), check)) {
            if (symbol.kind() == p.studio.compiler.services.FrontendSymbolKind.STRUCT
                    && symbol.name().equals(name)) {
                final var start =
                        SourceTokenPresentation.position(
                                symbol.start().line(), symbol.start().character(), source.bom());
                final var end =
                        SourceTokenPresentation.position(
                                symbol.end().line(), symbol.end().character(), source.bom());
                targets.add(
                        new DefinitionTarget(
                                source.id(),
                                source.path(),
                                source.request(),
                                source.text(),
                                start,
                                end));
            }
        }
    }

    private static ProjectSourceReader.SolutionSource solutionSource(Path path) {
        return new ProjectSourceReader.SolutionSource(DocumentRef.forPath(path).value());
    }

    private static EditorSymbol editorSymbol(
            CompilerLanguageServiceBridge.ExactSymbol symbol, SymbolSource source) {
        final var start =
                SourceTokenPresentation.position(
                        symbol.start().line(), symbol.start().character(), source.bom());
        final var end =
                SourceTokenPresentation.position(
                        symbol.end().line(), symbol.end().character(), source.bom());
        final var target =
                new DefinitionTarget(
                        source.id(), source.path(), source.request(), source.text(), start, end);
        return new EditorSymbol(
                symbol.name(),
                SymbolKind.valueOf(symbol.kind().name()),
                symbol.detail(),
                symbol.container(),
                target,
                symbol.children().stream().map(child -> editorSymbol(child, source)).toList());
    }

    private static SymbolResult workspaceSymbols(
            Workspace workspace,
            List<CompilerLanguageServiceBridge.ExactSymbol> symbols,
            Map<String, ProjectLanguageService.Document> revisions,
            Runnable checkCancelled) {
        final var root = workspace.editor.projectRoot();
        final var sources = new HashMap<Path, Optional<SymbolSource>>();
        final var targets = new ArrayList<EditorSymbol>();
        for (final var symbol : symbols) {
            checkCancelled.run();
            final var path = symbol.path();
            final var source =
                    sources.computeIfAbsent(
                            path,
                            ignored -> {
                                if (path.equals(root)
                                        || !path.startsWith(root)
                                        || !supportedOverlayText(symbol.text()))
                                    return Optional.empty();
                                final int bom = symbol.text().startsWith("\ufeff") ? 1 : 0;
                                if (bom != 0 && revisions.containsKey(path.toUri().toString()))
                                    return Optional.empty();
                                final var relative =
                                        root.relativize(path)
                                                .toString()
                                                .replace(java.io.File.separatorChar, '/');
                                return Optional.of(
                                        new SymbolSource(
                                                "local:" + path,
                                                relative,
                                                solutionSource(path),
                                                symbol.text(),
                                                bom));
                            });
            source.ifPresent(value -> targets.add(editorSymbol(symbol, value)));
        }
        checkCancelled.run();
        return new SymbolResult(SymbolStatus.READY, targets);
    }

    private DefinitionResult navigationTargets(
            Workspace workspace,
            LspProjectContext context,
            CompilerLanguageServiceBridge view,
            Optional<CompilerLanguageServiceBridge.NavigationTargets> locations,
            Runnable checkCancelled) {
        if (locations.isEmpty()) return new DefinitionResult(DefinitionStatus.INVALID_POSITION);
        final var navigation = locations.orElseThrow();
        final var intent =
                navigation.usages() ? NavigationIntent.USAGES : NavigationIntent.DEFINITION;
        if (navigation.targets().isEmpty()) {
            final var status =
                    navigation.usages() && navigation.hasLocations()
                            ? DefinitionStatus.UNAVAILABLE
                            : DefinitionStatus.NO_RESULT;
            return new DefinitionResult(status, List.of(), intent);
        }
        final var targets = new LinkedHashSet<DefinitionTarget>();
        final var installedRequests =
                new HashMap<Path, Optional<CompilerProjectBundledSources.DefinitionCandidate>>();
        final var root = workspace.editor.projectRoot();
        for (final var location : navigation.targets()) {
            checkCancelled.run();
            final var path = location.path();
            final boolean external = location.source() != null && location.source().readOnly();
            final int bom = location.text().startsWith("\ufeff") ? 1 : 0;
            final String text = location.text().substring(bom);
            if (!supportedOverlayText(text)) continue;
            final var start =
                    SourceTokenPresentation.position(
                            location.start().line(), location.start().character(), bom);
            final var end =
                    SourceTokenPresentation.position(
                            location.end().line(), location.end().character(), bom);
            if (external) {
                final var candidate =
                        installedRequests.computeIfAbsent(
                                path,
                                ignored ->
                                        installedDefinition(
                                                workspace,
                                                context,
                                                view,
                                                path,
                                                location.text(),
                                                checkCancelled));
                candidate.ifPresent(member ->
                        targets.add(
                                new DefinitionTarget(
                                        member.sourceId(),
                                        member.displayPath(),
                                        new ProjectSourceReader.InstalledSource(member.sourceId()),
                                        location.text(),
                                        start,
                                        end)));
            } else if (path.startsWith(root) && !path.equals(root)) {
                final var relative =
                        root.relativize(path).toString().replace(java.io.File.separatorChar, '/');
                targets.add(
                        new DefinitionTarget(
                                "local:" + path,
                                relative,
                                new ProjectSourceReader.SolutionSource(
                                        DocumentRef.forPath(path).value()),
                                location.text(),
                                start,
                                end));
            }
        }
        checkCancelled.run();
        return targets.isEmpty()
                ? new DefinitionResult(DefinitionStatus.UNAVAILABLE, List.of(), intent)
                : new DefinitionResult(DefinitionStatus.FOUND, List.copyOf(targets), intent);
    }

    private Optional<CompilerProjectBundledSources.DefinitionCandidate> installedDefinition(
            Workspace workspace,
            LspProjectContext context,
            CompilerLanguageServiceBridge view,
            Path path,
            String text,
            Runnable checkCancelled) {
        try {
            for (final var candidate :
                    new CompilerProjectBundledSources(workspace.project)
                            .definitionCandidates(path, checkCancelled)) {
                final var member = candidate.selection();
                final var exact =
                        view.viewerBundledSource(
                                context, member.family(), member.module(), member.member());
                checkCancelled.run();
                if (exact.isPresent()
                        && exact.orElseThrow().source().path().equals(path)
                        && exact.orElseThrow().source().text().equals(text))
                    return Optional.of(candidate);
            }
        } catch (java.io.IOException unavailable) {
            checkCancelled.run();
        }
        return Optional.empty();
    }

    private Optional<ReadOnlyView> openViewer(
            Workspace workspace,
            LspProjectContext context,
            ProjectSourceReader.Request request,
            ProjectSourceReader.Snapshot snapshot,
            BooleanSupplier cancelled)
            throws Exception {
        if (!workspace.project.languageId().equals(snapshot.languageId())) {
            return Optional.empty();
        }
        final var checkCancelled = (Runnable) () -> checkViewerRequest(workspace, cancelled);
        if (request instanceof ProjectSourceReader.InstalledSource installed) {
            if (!installed.sourceId().equals(snapshot.id())) {
                return Optional.empty();
            }
            final var selected =
                    new CompilerProjectBundledSources(workspace.project)
                            .installedSelection(installed.sourceId(), checkCancelled);
            if (selected.isEmpty()) return Optional.empty();
            final var member = selected.orElseThrow();
            final var viewerBridge = projectView(workspace, Map.of());
            checkCancelled.run();
            final var bundled =
                    viewerBridge.viewerBundledSource(
                            context, member.family(), member.module(), member.member());
            checkCancelled.run();
            if (bundled.isEmpty()) return Optional.empty();
            final var document = bundled.orElseThrow();
            final var source = document.source();
            final int bomWidth = source.text().startsWith("\ufeff") ? 1 : 0;
            if (snapshot.format().utf8Bom() != (bomWidth == 1)
                    || !snapshot.format().sha256().equals(source.revision())
                    || !source.text().substring(bomWidth).equals(snapshot.text())) {
                return Optional.empty();
            }
            final var consumer = workspace.sources.connect(null, false);
            boolean transferred = false;
            try {
                final var uri = workspace.sources.register(consumer, source);
                final var tokens =
                        bridge.externalSemanticTokens(context, uri, workspace.sources, consumer);
                final var presentation = viewerPresentation(context, tokens, document, bomWidth);
                final var view =
                        new Viewer(
                                workspace,
                                context,
                                source,
                                presentation,
                                consumer,
                                uri,
                                bomWidth,
                                member,
                                request,
                                snapshot,
                                () -> false);
                transferred = true;
                return Optional.of(view);
            } finally {
                if (!transferred) workspace.sources.release(consumer, null);
            }
        }

        final var reread =
                new CompilerProjectSourceReader(workspace.project)
                        .read(
                                request,
                                () -> {
                                    checkCancelled.run();
                                    return false;
                                });
        if (!(reread instanceof ProjectSourceReader.Snapshot current)
                || !current.equals(snapshot)) {
            return Optional.empty();
        }
        final var root = workspace.editor.projectRoot();
        final var path = root.resolve(current.path()).normalize();
        if (path.equals(root) || !path.startsWith(root)) return Optional.empty();
        final var viewerBridge = projectView(workspace, Map.of());
        checkCancelled.run();
        final var bound = viewerBridge.viewerProjectSource(context, path, current.text());
        checkCancelled.run();
        return bound.map(document -> {
            final var tokens = bridge.sourceSemanticTokens(context, document.source());
            return new Viewer(
                    workspace,
                    context,
                    document.source(),
                    viewerPresentation(context, tokens, document, 0),
                    null,
                    null,
                    0,
                    null,
                    request,
                    current,
                    () -> false);
        });
    }

    private ViewPresentation viewerPresentation(
            LspProjectContext context,
            p.studio.lsp.messages.BaselineSemanticTokens tokens,
            CompilerLanguageServiceBridge.ViewerDocument document,
            int bomWidth) {
        final var description = bridge.describeServer(context);
        final var diagnostics =
                document.issues().stream()
                        .map(issue ->
                                new ViewDiagnostic(
                                        SourceTokenPresentation.position(
                                                issue.startLine(),
                                                issue.startCharacter(),
                                                bomWidth),
                                        SourceTokenPresentation.position(
                                                issue.endLine(), issue.endCharacter(), bomWidth),
                                        switch (issue.severity()) {
                                            case ERROR -> Severity.ERROR;
                                            case WARNING -> Severity.WARNING;
                                            case INFORMATION -> Severity.INFO;
                                        },
                                        issue.code(),
                                        issue.message(),
                                        issue.source(),
                                        diagnosticTemplate(issue.data()),
                                        diagnosticParameters(issue.data())))
                        .toList();
        return SourceTokenPresentation.view(
                tokens.tokens(),
                diagnostics,
                true,
                description.visualThemes(),
                description.activeVisualThemeId(),
                bomWidth);
    }

    private static java.util.Map<?, ?> diagnosticDetails(java.util.Map<String, Object> data) {
        if (data.get("prometeu") instanceof java.util.Map<?, ?> envelope
                && envelope.get("issue") instanceof java.util.Map<?, ?> issue) return issue;
        return java.util.Map.of();
    }

    private static String diagnosticTemplate(java.util.Map<String, Object> data) {
        return diagnosticDetails(data).get("templateId") instanceof String template ? template : "";
    }

    private static java.util.Map<String, String> diagnosticParameters(
            java.util.Map<String, Object> data) {
        if (!(diagnosticDetails(data).get("templateParameters") instanceof java.util.Map<?, ?> raw))
            return java.util.Map.of();
        var result = new java.util.HashMap<String, String>();
        raw.forEach((key, value) -> {
            if (key instanceof String k && value instanceof String v) result.put(k, v);
        });
        return java.util.Map.copyOf(result);
    }

    private final class Viewer implements ReadOnlyView {
        private final Workspace workspace;
        private final LspProjectContext context;
        private final AtomicReference<FrontendSourceDocument> source;
        private final ViewPresentation presentation;
        private final String consumer;
        private final String uri;
        private final int bomWidth;
        private final CompilerProjectBundledSources.InstalledSelection installed;
        private final ProjectSourceReader.Request sourceRequest;
        private final ProjectSourceReader.Snapshot sourceSnapshot;
        private final BooleanSupplier invalid;

        Viewer(
                Workspace workspace,
                LspProjectContext context,
                FrontendSourceDocument source,
                ViewPresentation presentation,
                String consumer,
                String uri,
                int bomWidth,
                CompilerProjectBundledSources.InstalledSelection installed,
                ProjectSourceReader.Request sourceRequest,
                ProjectSourceReader.Snapshot sourceSnapshot,
                BooleanSupplier invalid) {
            this.workspace = workspace;
            this.context = context;
            this.source = new AtomicReference<>(source);
            this.presentation = presentation;
            this.consumer = consumer;
            this.uri = uri;
            this.bomWidth = bomWidth;
            this.installed = installed;
            this.sourceRequest = sourceRequest;
            this.sourceSnapshot = sourceSnapshot;
            this.invalid = invalid;
        }

        @Override
        public ViewPresentation presentation() {
            return presentation;
        }

        @Override
        public CompletionStage<Optional<String>> hover(Position position) {
            return hover(position, java.util.Locale.ENGLISH);
        }

        @Override
        public CompletionStage<Optional<String>> hover(Position position, java.util.Locale locale) {
            return submitViewerRequest(
                    workspace,
                    () -> source.get() == null || invalid.getAsBoolean(),
                    () -> {
                        final var document = source.get();
                        if (document == null) return Optional.empty();
                        final int character =
                                position.character() + (position.line() == 0 ? bomWidth : 0);
                        final var result =
                                consumer == null
                                        ? bridge.sourceHover(
                                                context,
                                                document,
                                                position.line(),
                                                character,
                                                locale,
                                                workspace.project.stdlibVersion())
                                        : bridge.externalSymbolHover(
                                                context,
                                                uri,
                                                position.line(),
                                                character,
                                                workspace.sources,
                                                consumer,
                                                locale,
                                                workspace.project.stdlibVersion());
                        return result.map(BaselineHover::markdown);
                    },
                    ignored -> {});
        }

        @Override
        public CompletionStage<DefinitionResult> definition(
                Position position, BooleanSupplier cancelled) {
            final BooleanSupplier abandoned =
                    () ->
                            cancelled.getAsBoolean()
                                    || source.get() == null
                                    || invalid.getAsBoolean();
            return submitViewerRequest(
                    workspace,
                    abandoned,
                    () -> {
                        if (!bridge.describeServer(context).definitionSupported()) {
                            return new DefinitionResult(DefinitionStatus.UNSUPPORTED);
                        }
                        final var document = source.get();
                        if (document == null) return new DefinitionResult(DefinitionStatus.STALE);
                        final var editors = editorSnapshot(workspace);
                        final var view = projectView(workspace, overlays(editors));
                        final Runnable checkCancelled =
                                () -> checkViewerRequest(workspace, abandoned);
                        final int character =
                                position.character() + (position.line() == 0 ? bomWidth : 0);
                        final var refreshed =
                                installed == null
                                        ? view.viewerProjectSource(
                                                context, document.path(), document.text())
                                        : view.viewerBundledSource(
                                                context,
                                                installed.family(),
                                                installed.module(),
                                                installed.member());
                        checkCancelled.run();
                        if (refreshed.isEmpty())
                            return new DefinitionResult(DefinitionStatus.UNAVAILABLE);
                        final var exact = refreshed.orElseThrow().source();
                        if (!exact.path().equals(document.path())
                                || !exact.revision().equals(document.revision())) {
                            return new DefinitionResult(DefinitionStatus.STALE);
                        }
                        final var locations =
                                view.sourceNavigation(
                                        context, exact, position.line(), character, checkCancelled);
                        final var result =
                                navigationTargets(
                                        workspace, context, view, locations, checkCancelled);
                        return editors.equals(editorSnapshot(workspace))
                                ? result
                                : new DefinitionResult(DefinitionStatus.STALE);
                    },
                    ignored -> {});
        }

        @Override
        public CompletionStage<SymbolResult> documentSymbols(BooleanSupplier cancelled) {
            if (sourceRequest == null)
                return CompletableFuture.completedFuture(
                        new SymbolResult(SymbolStatus.UNSUPPORTED));
            final BooleanSupplier abandoned =
                    () ->
                            cancelled.getAsBoolean()
                                    || source.get() == null
                                    || invalid.getAsBoolean();
            return submitViewerRequest(
                    workspace,
                    abandoned,
                    () -> {
                        if (!bridge.describeServer(context).documentSymbolsSupported())
                            return new SymbolResult(SymbolStatus.UNSUPPORTED);
                        final var document = source.get();
                        if (document == null) return new SymbolResult(SymbolStatus.STALE);
                        final var observed =
                                new CompilerProjectSourceReader(workspace.project)
                                        .read(sourceRequest, abandoned);
                        if (!sourceSnapshot.equals(observed))
                            return new SymbolResult(SymbolStatus.STALE);
                        final Runnable check = () -> checkViewerRequest(workspace, abandoned);
                        final var symbols = bridge.sourceDocumentSymbols(context, document, check);
                        final var exact =
                                sourceSnapshot.format().utf8Bom()
                                        ? "\ufeff" + sourceSnapshot.text()
                                        : sourceSnapshot.text();
                        final var target =
                                new SymbolSource(
                                        sourceSnapshot.id(),
                                        sourceSnapshot.path(),
                                        sourceRequest,
                                        exact,
                                        bomWidth);
                        check.run();
                        return new SymbolResult(
                                SymbolStatus.READY,
                                symbols.stream()
                                        .map(symbol -> editorSymbol(symbol, target))
                                        .toList());
                    },
                    ignored -> {});
        }

        private Optional<FrontendSourceDocument> currentSource(BooleanSupplier cancelled) {
            final var exact = source.get();
            if (exact == null || sourceRequest == null || invalid.getAsBoolean())
                return Optional.empty();
            final var current =
                    new CompilerProjectSourceReader(workspace.project)
                            .read(sourceRequest, cancelled);
            return source.get() == exact && sourceSnapshot.equals(current)
                    ? Optional.of(exact)
                    : Optional.empty();
        }

        private SymbolSource structuralSource() {
            final var exact =
                    sourceSnapshot.format().utf8Bom()
                            ? "\ufeff" + sourceSnapshot.text()
                            : sourceSnapshot.text();
            return new SymbolSource(
                    sourceSnapshot.id(), sourceSnapshot.path(), sourceRequest, exact, bomWidth);
        }

        @Override
        public CompletionStage<StructureResult> structure(BooleanSupplier cancelled) {
            if (sourceRequest == null)
                return CompletableFuture.completedFuture(
                        new StructureResult(StructureStatus.UNSUPPORTED));
            return submitViewerRequest(
                    workspace,
                    cancelled,
                    () -> {
                        final var capabilities = bridge.describeServer(context);
                        if (!capabilities.foldingRangesSupported()
                                && !capabilities.documentLinksSupported()) {
                            return new StructureResult(StructureStatus.UNSUPPORTED);
                        }
                        final var exact = currentSource(cancelled);
                        if (exact.isEmpty()) return new StructureResult(StructureStatus.STALE);
                        final var editors = boundEditorDocuments(workspace);
                        final var view =
                                projectView(
                                        workspace, overlays(editorSnapshot(workspace, editors)));
                        final Runnable check = () -> checkViewerRequest(workspace, cancelled);
                        final var document = exact.orElseThrow();
                        final var structure =
                                installed == null
                                        ? view.editorStructure(
                                                context, document.path(), document.text(), check)
                                        : view.sourceStructure(context, document, check);
                        final var result =
                                mapStructure(
                                        workspace,
                                        context,
                                        view,
                                        structure,
                                        capabilities,
                                        bomWidth,
                                        check);
                        return source.get() == document
                                        && editors.equals(boundEditorDocuments(workspace))
                                ? result
                                : new StructureResult(StructureStatus.STALE);
                    },
                    ignored -> {});
        }

        @Override
        public CompletionStage<SelectionResult> selectionRanges(
                Position position, BooleanSupplier cancelled) {
            if (sourceRequest == null)
                return CompletableFuture.completedFuture(
                        new SelectionResult(StructureStatus.UNSUPPORTED));
            return submitViewerRequest(
                    workspace,
                    cancelled,
                    () -> {
                        if (!bridge.describeServer(context).selectionRangesSupported()) {
                            return new SelectionResult(StructureStatus.UNSUPPORTED);
                        }
                        final var exact = currentSource(cancelled);
                        if (exact.isEmpty()) return new SelectionResult(StructureStatus.STALE);
                        final var document = exact.orElseThrow();
                        final Runnable check = () -> checkViewerRequest(workspace, cancelled);
                        final var ranges =
                                bridge.editorSelections(
                                        context,
                                        document.path(),
                                        document.text(),
                                        compilerPosition(position, bomWidth),
                                        check);
                        return source.get() == document
                                ? new SelectionResult(
                                        StructureStatus.READY, mapRanges(ranges, bomWidth))
                                : new SelectionResult(StructureStatus.STALE);
                    },
                    ignored -> {});
        }

        @Override
        public CompletionStage<CallHierarchyResult> prepareCallHierarchy(
                Position position, BooleanSupplier cancelled) {
            if (sourceRequest == null)
                return CompletableFuture.completedFuture(
                        new CallHierarchyResult(StructureStatus.UNSUPPORTED));
            return submitViewerRequest(
                    workspace,
                    cancelled,
                    () -> {
                        if (!bridge.describeServer(context).callHierarchySupported()) {
                            return new CallHierarchyResult(StructureStatus.UNSUPPORTED);
                        }
                        final var origin =
                                new CallOrigin(
                                        boundEditorDocuments(workspace),
                                        null,
                                        this,
                                        structuralSource());
                        return queryHierarchy(
                                workspace,
                                context,
                                origin,
                                compilerPosition(position, bomWidth),
                                null,
                                false,
                                cancelled);
                    },
                    ignored -> {});
        }

        @Override
        public void close() {
            if (source.getAndSet(null) != null && consumer != null) {
                workspace.retireViewerConsumer(consumer);
            }
        }
    }

    @Override
    public DocumentHandoff documents(
            ProjectReference project, java.util.function.Supplier<ManualLease> editing) {
        var workspace = require(context(project));
        workspace.editing = Objects.requireNonNull(editing);
        return new DocumentHandoff() {
            public CompletionStage<Boolean> hasUnsavedChanges() {
                try {
                    for (var document : workspace.editorVersions.values())
                        if (!java.nio.file.Files.readString(
                                        Path.of(java.net.URI.create(document.uri())))
                                .equals(document.text()))
                            return CompletableFuture.completedFuture(true);
                    return CompletableFuture.completedFuture(false);
                } catch (Exception failure) {
                    return CompletableFuture.failedFuture(failure);
                }
            }

            public CompletionStage<Void> saveAll() {
                // Persistence belongs to the editor. Admission must never silently write drafts.
                return hasUnsavedChanges()
                        .thenAccept(dirty -> {
                            if (dirty)
                                throw new IllegalStateException(
                                        "Save the editor documents explicitly");
                        });
            }

            public CompletionStage<Void> refreshFromDisk() {
                try {
                    var refreshed = new HashMap<String, ProjectLanguageService.Document>();
                    for (var document : workspace.editorVersions.values()) {
                        Path path = Path.of(java.net.URI.create(document.uri()));
                        if (java.nio.file.Files.isRegularFile(path))
                            refreshed.put(
                                    document.uri(),
                                    new ProjectLanguageService.Document(
                                            document.uri(),
                                            Math.addExact(document.version(), 1),
                                            java.nio.file.Files.readString(path)));
                    }
                    workspace.editorVersions.clear();
                    workspace.editorVersions.putAll(refreshed);
                    return CompletableFuture.completedFuture(null);
                } catch (Exception failure) {
                    return CompletableFuture.failedFuture(failure);
                }
            }
        };
    }

    @Override
    public void shutdown(ProjectReference project) {
        Path root = key(project.rootPath());
        var workspace = projects.get(root);
        if (workspace == null) return;
        workspace.closing = true;
        workspace.requests.shutdownNow();
        workspace.connections.forEach(Connection::cancel);
        workspace.pending.forEach(f ->
                f.completeExceptionally(
                        new IllegalStateException("Project language service closed")));
        boolean interrupted = Thread.interrupted();
        try {
            if (!workspace.requests.awaitTermination(2, TimeUnit.SECONDS)
                    || workspace.connections.stream().anyMatch(c -> !c.workers.isTerminated()))
                throw new IllegalStateException(
                        "Project language workers have not terminated; retry cleanup");
            queries.endTask(workspace.editor);
            workspace.sources.close();
            projects.remove(root, workspace);
        } catch (InterruptedException stop) {
            interrupted = true;
            throw new IllegalStateException("Language cleanup interrupted", stop);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        closed = true;
        for (var workspace : List.copyOf(projects.values())) shutdown(workspace.project);
    }

    final class Connection implements AutoCloseable {
        final Path root;
        final Workspace workspace;
        final ThreadPoolExecutor workers = executor("studio-internal-language", 32);
        final PrometeuLanguageServer implementation;
        final ExternalSourceLanguageServer server;
        final LanguageQueryExecution execution;
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final AtomicBoolean disposed = new AtomicBoolean();

        Connection(
                Path root,
                Workspace workspace,
                LspProjectContext context,
                LanguageClient client,
                LanguageQueryExecution execution,
                Map<Path, String> overlays) {
            this.root = root;
            this.workspace = workspace;
            this.execution = execution;
            implementation =
                    new PrometeuLanguageServer(
                            context, projectView(workspace, overlays), workspace.sources);
            implementation.connect(client);
            server = proxy(ExternalSourceLanguageServer.class, protocol.apply(implementation));
            execution.own(this::cancel);
        }

        void cancel() {
            workers.shutdownNow();
        }

        @SuppressWarnings("unchecked")
        <T> T proxy(Class<T> type, Object target) {
            return (T)
                    Proxy.newProxyInstance(
                            type.getClassLoader(),
                            new Class<?>[] {type},
                            (self, method, args) -> {
                                if (method.getDeclaringClass() == Object.class)
                                    return method.invoke(target, args);
                                if (method.getName().equals("getTextDocumentService"))
                                    return proxy(
                                            TextDocumentService.class,
                                            ((ExternalSourceLanguageServer) target)
                                                    .getTextDocumentService());
                                if (method.getName().equals("getWorkspaceService"))
                                    return proxy(
                                            WorkspaceService.class,
                                            ((ExternalSourceLanguageServer) target)
                                                    .getWorkspaceService());
                                var result = new CompletableFuture<Object>();
                                try {
                                    workers.execute(() -> {
                                        try {
                                            verify(this);
                                            if (failure.get() != null)
                                                throw new CompletionException(failure.get());
                                            Object value = method.invoke(target, args);
                                            if (value instanceof CompletableFuture<?> pending) {
                                                execution.own(() -> pending.cancel(true));
                                                result.whenComplete((ignored, problem) -> {
                                                    if (result.isCancelled()) pending.cancel(true);
                                                });
                                                pending.whenComplete((response, problem) -> {
                                                    if (problem == null) result.complete(response);
                                                    else result.completeExceptionally(problem);
                                                });
                                            } else result.complete(value);
                                        } catch (Throwable problem) {
                                            Throwable cause =
                                                    problem
                                                                    instanceof
                                                                    InvocationTargetException
                                                                            invoked
                                                            ? invoked.getCause()
                                                            : problem;
                                            failure.compareAndSet(null, cause);
                                            result.completeExceptionally(cause);
                                        }
                                    });
                                } catch (RejectedExecutionException rejected) {
                                    result.completeExceptionally(rejected);
                                }
                                return method.getReturnType() == void.class ? null : result;
                            });
        }

        @Override
        public void close() {
            if (!disposed.compareAndSet(false, true)) return;
            execution.finishWorkers(workers);
            try {
                implementation.disconnected();
            } finally {
                workspace.connections.remove(this);
                workspace.admission.release();
            }
        }
    }
}
