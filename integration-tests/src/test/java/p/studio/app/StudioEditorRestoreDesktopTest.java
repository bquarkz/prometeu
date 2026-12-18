package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioEditorAppearanceSupport.*;
import static p.studio.app.StudioSourcePumpSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.scene.control.ListView;
import javafx.scene.control.Tab;
import javafx.scene.paint.Color;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectSourceReader;
import p.studio.api.project.ProjectTarget;
import p.studio.api.session.ProjectDocuments;
import p.studio.api.session.ProjectLanguageService;
import p.studio.app.compiler.CompilerProjectBundledSources;
import p.studio.app.compiler.CompilerProjectSolution;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.core.session.LspLifecyclePort;

@Tag("integration")
class StudioEditorRestoreDesktopTest extends StudioDesktopWindowSupport {
    @TempDir Path temporary;

    @BeforeAll
    static void start() throws Exception {
        startFx();
    }

    @AfterAll
    static void end() {
        endFx();
    }

    @Test
    void codeRestoresDiagnosticsWhenAuthoredDataSourceHasSyntaxErrors() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var created =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Data syntax",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var project = catalog.openProject(created.rootPath().toRealPath());
        var root = project.rootPath();
        Files.createDirectories(root.resolve("src/enemy"));
        var path = project.rootPath().resolve("src/enemy/main.pbs");
        Files.writeString(
                path,
                """
                [Data] rom EnemyDef { hp: int = 8; }
                declare struct EnemyBehaviour() {
                    fn tick() {
                        let numbers = new list<int>();
                        numbers.add(1);
                        numbers.
                        for i: int from 0 until 4 { }
                        let fields = new array<str>(2);
                        fields[0] = "value";
                    }
                }
                """);
        Files.writeString(
                path.resolveSibling("mod.barrel"),
                "pub rom EnemyDef;\npub struct EnemyBehaviour;\n");
        Files.createDirectories(root.resolve("assets/.prometeu"));
        Files.createDirectories(root.resolve("assets/data/enemy"));
        Files.writeString(
                root.resolve("assets/.prometeu/index.json"),
                """
                {"schema_version":1,"next_asset_id":2,"assets":[{"asset_id":1,"root":"data/enemy","included_in_build":true}]}
                """);
        Files.writeString(
                root.resolve("assets/data/enemy/asset.json"),
                """
                {"schema_version":1,"type":"rom","name":"enemy","model":"EnemyDef","authoring":{"hp":8}}
                """);
        var reference = new CodeDocumentRef(CodeDocumentRef.Kind.SOLUTION, path.toString());
        states.save(
                project,
                states.load(project)
                        .withCodeDocumentsState(
                                new CodeDocumentsState(List.of(reference), reference)));
        var access = new ProjectAccessRegistry();
        try (var packer = p.packer.Packer.bootstrap(mapper, event -> {});
                var operations = Executors.newSingleThreadExecutor()) {
            var configuration = new StudioApplicationConfiguration();
            var layouts = configuration.glyphBankLayoutSource(packer.workspaceService(), mapper);
            var knowledge =
                    new p.studio.app.compiler.CompilerProjectKnowledge(
                            access, catalog, mapper, layouts);
            try (var language =
                            new p.studio.app.lsp.InProcessLanguageWorkspace(
                                    layouts, null, catalog, knowledge, mapper);
                    var sessions =
                            configuration.projectSessionFactory(
                                    states,
                                    setups,
                                    language,
                                    access,
                                    new ExecutorOperationExecutor(operations),
                                    p.studio.api.automation.AutomationConnectionLifecycle.none(),
                                    p.studio.api.automation.AgentIntegrationPreparation
                                            .unavailable(),
                                    null,
                                    null,
                                    null);
                    var h =
                            launch(
                                    catalog,
                                    known,
                                    setups,
                                    windows,
                                    noRuntimeSettings(),
                                    null,
                                    sessions)) {
                openCode(h, project);
                await(() -> fx(() -> activeDocumentIs(h.stage, "main.pbs", "src/enemy/main.pbs")));
                fire(h.stage, "code-show-problems");
                await(() -> fx(() -> semanticCurrent(activeDocumentEditor(h.stage))));
                var editor = fx(() -> activeDocumentEditor(h.stage));
                assertFalse(fx(() -> codeStylesAt(editor, 0)).isEmpty());
                assertFalse(
                        fx(() ->
                                ((ListView<?>) h.stage.getScene().lookup("#code-problems-list"))
                                        .getItems()
                                        .isEmpty()));
            }
        }
    }

    @Test
    void codeRestoresWorkshopSemanticColorsAfterTheSavedTabsSettle() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var states = new ProjectLocalStudioStateStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var root = catalog.projectsRoot().resolve("beacon-workshop");
        BeaconWorkshopFixture.extract(root, mapper);
        var project = catalog.openProject(root.toRealPath());
        var files = List.of("workshop.pbs", "motion.pbs", "mod.barrel", "main.pbs");
        var paths = files.stream().map(name -> "src/game/" + name).toList();
        var references =
                paths.stream()
                        .map(path ->
                                new CodeDocumentRef(
                                        CodeDocumentRef.Kind.SOLUTION,
                                        project.rootPath().resolve(path).toString()))
                        .toList();
        var saved = new CodeDocumentsState(references, references.getFirst());
        var original = Files.readString(root.resolve(paths.getFirst()));
        var access = new ProjectAccessRegistry();
        var reader = new p.studio.app.compiler.CompilerProjectSourceReader(project);
        for (var reference : references) {
            assertInstanceOf(
                    ProjectSourceReader.Snapshot.class,
                    reader.read(
                            new ProjectSourceReader.SolutionSource(reference.value()), () -> false),
                    reference.value());
        }
        var holdNextMain = new AtomicReference<HeldSourceRead>();
        var heldReader =
                new ProjectSourceReader() {
                    @Override
                    public Result read(Request request, BooleanSupplier cancelled) {
                        return reader.read(request, cancelled);
                    }

                    @Override
                    public Prepared readPrepared(Request request, BooleanSupplier cancelled) {
                        var prepared = reader.readPrepared(request, cancelled);
                        if (request.equals(new SolutionSource(references.getLast().value()))) {
                            var hold = holdNextMain.getAndSet(null);
                            if (hold != null) {
                                hold.cancelled.set(cancelled);
                                hold.started.countDown();
                                try {
                                    assertTrue(
                                            hold.release.await(10, TimeUnit.SECONDS),
                                            "Release the held Workshop source read");
                                } catch (InterruptedException interrupted) {
                                    Thread.currentThread().interrupt();
                                    throw new AssertionError(interrupted);
                                }
                            }
                        }
                        return prepared;
                    }
                };
        try (var packer = p.packer.Packer.bootstrap(mapper, event -> {});
                var operations = Executors.newSingleThreadExecutor()) {
            var configuration = new StudioApplicationConfiguration();
            var layouts = configuration.glyphBankLayoutSource(packer.workspaceService(), mapper);
            var knowledge =
                    new p.studio.app.compiler.CompilerProjectKnowledge(
                            access, catalog, mapper, layouts);
            try (var backend =
                    new p.studio.app.lsp.InProcessLanguageWorkspace(
                            layouts, null, catalog, knowledge, mapper)) {
                var language = new WorkshopRestoreLanguage(backend);
                try (var sessions =
                                new DefaultProjectSessionFactory(
                                        states,
                                        setups,
                                        language,
                                        access,
                                        new ExecutorOperationExecutor(operations),
                                        p.studio.api.automation.AutomationConnectionLifecycle
                                                .none(),
                                        p.studio.api.automation.AgentIntegrationPreparation
                                                .unavailable(),
                                        ref -> Optional.of(new CompilerProjectSolution(ref)),
                                        ref -> Optional.of(new CompilerProjectBundledSources(ref)),
                                        ref -> Optional.of(heldReader));
                        var h =
                                launch(
                                        catalog,
                                        known,
                                        setups,
                                        windows,
                                        noRuntimeSettings(),
                                        null,
                                        sessions,
                                        Executors.newSingleThreadExecutor())) {
                    var scene = h.stage.getScene();
                    var frames = new ArrayList<WorkshopFrame>();
                    Runnable sample =
                            () -> {
                                if (activeDocumentIs(
                                        h.stage, "workshop.pbs", "src/game/workshop.pbs")) {
                                    var frame = workshopFrame(h.stage);
                                    if (frame != null) {
                                        frames.add(frame);
                                    }
                                }
                            };
                    fx(() -> {
                        scene.addPostLayoutPulseListener(sample);
                        return null;
                    });
                    try {
                        openCode(h, project);
                        var tree = showFilesForOpening(h);
                        var manual = language.holdWorkshopView();
                        try {
                            openDocumentLeaf(tree, "workshop.pbs");
                            manual.ready.get(10, TimeUnit.SECONDS);
                            awaitPreparingWorkshop(h, frames);
                            captureNaturalScene(h.stage, "first-paint-workshop-manual-preparing");
                        } finally {
                            manual.release.complete(null);
                        }
                        awaitWorkshopFirstFrame(frames, "manual open");
                        awaitWorkshopSemanticColors(h, List.of(files.getFirst()), original);
                        assertEquals(List.of(Set.of(paths.getFirst())), language.workshopRequests);
                        capture(h.stage, "first-paint-workshop-manual-ready");
                        closeProject(h);

                        states.save(project, states.load(project).withCodeDocumentsState(saved));
                        language.workshopRequests.clear();
                        fx(() -> {
                            frames.clear();
                            return null;
                        });
                        var heldMain = new HeldSourceRead();
                        var restore = language.holdWorkshopView();
                        holdNextMain.set(heldMain);
                        try {
                            openCode(h, project);
                            heldMain.awaitStart();
                            awaitPreparingWorkshop(h, frames);
                            // The serial coordinator has already dispatched any request queued by
                            // Workshop's activation.
                            assertTrue(
                                    language.workshopRequests.isEmpty(),
                                    "Editable semantic requests must wait for main.pbs");
                            heldMain.release.countDown();
                            restore.ready.get(10, TimeUnit.SECONDS);
                            awaitPreparingWorkshop(h, frames);
                            captureNaturalScene(h.stage, "first-paint-workshop-restore-preparing");
                        } finally {
                            heldMain.release.countDown();
                            restore.release.complete(null);
                        }
                        awaitWorkshopFirstFrame(frames, "saved tab restore");
                        awaitWorkshopSemanticColors(h, files, original);
                        assertEquals(List.of(Set.copyOf(paths)), language.workshopRequests);
                        capture(h.stage, "first-paint-workshop-restore-ready");
                        closeProject(h);
                        assertEquals(saved, states.load(project).codeDocumentsState());
                    } finally {
                        fx(() -> {
                            scene.removePostLayoutPulseListener(sample);
                            return null;
                        });
                    }

                    language.workshopRequests.clear();
                    var cancelledMain = new HeldSourceRead();
                    holdNextMain.set(cancelledMain);
                    try {
                        openCode(h, project);
                        cancelledMain.awaitStart();
                        fx(() -> {
                            h.window.requestCloseProject();
                            return null;
                        });
                        await(() -> cancelledMain.cancelled.get().getAsBoolean());
                    } finally {
                        cancelledMain.release.countDown();
                    }
                    await(() ->
                            fx(() ->
                                    h.window.projectSession() == null
                                            && h.window.launcherStage().isShowing()));
                    assertTrue(
                            language.workshopRequests.isEmpty(),
                            "Closing the project must not start old presentation work");

                    var missing =
                            new CodeDocumentRef(
                                    CodeDocumentRef.Kind.SOLUTION,
                                    project.rootPath().resolve("src/missing.pbs").toString());
                    var withMissing = new ArrayList<>(references);
                    withMissing.add(missing);
                    states.save(
                            project,
                            states.load(project)
                                    .withCodeDocumentsState(
                                            new CodeDocumentsState(withMissing, saved.active())));
                    openCode(h, project);
                    awaitWorkshopSemanticColors(h, files, original);
                    assertEquals(List.of(Set.copyOf(paths)), language.workshopRequests);
                    assertEquals(original, Files.readString(root.resolve(paths.getFirst())));
                }
            }
        }
    }

    private record WorkshopFrame(
            Bounds bounds,
            boolean preparing,
            boolean codeVisible,
            boolean semantic,
            boolean importedType,
            boolean factory) {}

    private static WorkshopFrame workshopFrame(Stage stage) {
        var tab = openDocumentTabs(stage).getSelectionModel().getSelectedItem();
        var content = tab.getContent();
        if (!visibleInWindow(content)) {
            return null;
        }
        var editor = activeDocumentEditor(stage);
        var codeBounds = editor.localToScene(editor.getLayoutBounds());
        var glyphs =
                editor.lookupAll(".paragraph-text .text").stream()
                        .filter(Text.class::isInstance)
                        .map(Text.class::cast)
                        .filter(token -> !token.getText().isBlank() && visibleInWindow(token))
                        .filter(token ->
                                codeBounds.intersects(token.localToScene(token.getBoundsInLocal())))
                        .toList();
        return new WorkshopFrame(
                content.localToScene(content.getLayoutBounds()),
                visibleInWindow(content.lookup("#code-document-preparation")),
                !glyphs.isEmpty(),
                semanticCurrent(editor),
                glyphsHavePaint(glyphs, "AnimationError", Color.web("#ff7b72")),
                glyphsHavePaint(glyphs, "create_robot", Color.web("#7ee787")));
    }

    private static boolean glyphsHavePaint(List<Text> glyphs, String text, Color fill) {
        var matches = glyphs.stream().filter(token -> token.getText().equals(text)).toList();
        return !matches.isEmpty()
                && matches.stream().allMatch(token -> fill.equals(token.getFill()));
    }

    private static void awaitPreparingWorkshop(Harness h, List<WorkshopFrame> frames)
            throws Exception {
        int previous =
                fx(() -> {
                    Platform.requestNextPulse();
                    return frames.size();
                });
        await(() -> fx(() -> frames.size() > previous && frames.getLast().preparing()));
        fx(() -> {
            assertTrue(frames.stream().noneMatch(WorkshopFrame::codeVisible), frames::toString);
            var editor = activeDocumentEditor(h.stage);
            assertFalse(visibleInWindow(editor));
            assertTrue(editor.isDisabled());
            assertFalse((Boolean) editorCall(editor, "isEditable"));
            editor.requestFocus();
            assertFalse(
                    editor.isFocused(),
                    "Preparation must keep the hidden editor out of the focus chain");
            return null;
        });
    }

    private static void awaitWorkshopFirstFrame(List<WorkshopFrame> frames, String opening)
            throws Exception {
        await(() -> fx(() -> frames.stream().anyMatch(WorkshopFrame::codeVisible)));
        var observed = fx(() -> List.copyOf(frames));
        var firstPaint =
                observed.stream().filter(WorkshopFrame::codeVisible).findFirst().orElseThrow();
        assertTrue(
                firstPaint.semantic()
                        && firstPaint.importedType()
                        && firstPaint.factory()
                        && !firstPaint.preparing(),
                () ->
                        "First visible glyphs must have exact semantic colors on "
                                + opening
                                + ": "
                                + observed.stream().distinct().toList());
        var prior =
                observed.subList(0, observed.indexOf(firstPaint)).stream()
                        .filter(WorkshopFrame::preparing)
                        .reduce((before, after) -> after)
                        .orElseThrow();
        assertEquals(
                prior.bounds(),
                firstPaint.bounds(),
                "Preparation and the editor must occupy the same geometry");
        System.out.println(
                "Workshop "
                        + opening
                        + " natural presentation pulses ("
                        + observed.size()
                        + "): "
                        + observed.stream().distinct().toList());
    }

    private static void awaitWorkshopSemanticColors(Harness h, List<String> files, String original)
            throws Exception {
        await(() ->
                fx(() ->
                        activeDocumentIs(h.stage, "workshop.pbs", "src/game/workshop.pbs")
                                && semanticCurrent(activeDocumentEditor(h.stage))));
        fx(() -> {
            var editor = activeDocumentEditor(h.stage);
            h.stage.getScene().getRoot().applyCss();
            h.stage.getScene().getRoot().layout();
            assertTokenPaint(editor, "AnimationError", "#ff7b72");
            assertTokenPaint(editor, "create_robot", "#7ee787");
            assertEquals(
                    files, openDocumentTabs(h.stage).getTabs().stream().map(Tab::getText).toList());
            assertEquals(original, editorText(editor));
            assertEquals(0, editorCall(editor, "getCaretPosition"));
            assertFalse((Boolean) editorCall(editor, "isUndoAvailable"));
            assertEquals(
                    "Problems: 0",
                    h.stage.getScene().lookup("#code-show-problems").getAccessibleText());
            return null;
        });
    }

    private static final class WorkshopRestoreLanguage implements LspLifecyclePort {
        private final LspLifecyclePort backend;
        private final AtomicReference<HeldWorkshopView> nextView = new AtomicReference<>();
        private volatile Supplier<List<ProjectDocuments.Document>> editors;
        final List<Set<String>> workshopRequests = new CopyOnWriteArrayList<>();

        WorkshopRestoreLanguage(LspLifecyclePort backend) {
            this.backend = backend;
        }

        HeldWorkshopView holdWorkshopView() {
            var held = new HeldWorkshopView();
            assertTrue(nextView.compareAndSet(null, held));
            return held;
        }

        @Override
        public void boot(ProjectReference project) {
            backend.boot(project);
        }

        @Override
        public void shutdown(ProjectReference project) {
            backend.shutdown(project);
        }

        @Override
        public void bindEditorDocuments(
                ProjectReference project, Supplier<List<ProjectDocuments.Document>> documents) {
            editors = documents;
            backend.bindEditorDocuments(project, documents);
        }

        @Override
        public ProjectLanguageService language(ProjectReference project) {
            var language = backend.language(project);
            var liveEditors = editors;
            return new ProjectLanguageService() {
                @Override
                public CompletionStage<Result> query(Request request) {
                    return language.query(request);
                }

                @Override
                public Optional<ViewPresentation> editorLexicalPresentation(
                        ProjectDocuments.Document document, BooleanSupplier cancelled) {
                    return language.editorLexicalPresentation(document, cancelled);
                }

                @Override
                public CompletionStage<Optional<ReadOnlyView>> openEditorView(
                        ProjectDocuments.Document document, BooleanSupplier cancelled) {
                    HeldWorkshopView held = null;
                    if (document.path().equals("src/game/workshop.pbs")) {
                        workshopRequests.add(
                                liveEditors.get().stream()
                                        .map(ProjectDocuments.Document::path)
                                        .collect(java.util.stream.Collectors.toUnmodifiableSet()));
                        held = nextView.getAndSet(null);
                    }
                    var actual = language.openEditorView(document, cancelled);
                    return held == null ? actual : held.delay(actual);
                }
            };
        }
    }

    private static final class HeldWorkshopView {
        final CompletableFuture<Void> ready = new CompletableFuture<>();
        final CompletableFuture<Void> release = new CompletableFuture<>();

        CompletionStage<Optional<ProjectLanguageService.ReadOnlyView>> delay(
                CompletionStage<Optional<ProjectLanguageService.ReadOnlyView>> actual) {
            var result = new CompletableFuture<Optional<ProjectLanguageService.ReadOnlyView>>();
            actual.whenComplete((view, failure) -> {
                if (failure != null) {
                    ready.completeExceptionally(failure);
                    result.completeExceptionally(failure);
                    return;
                }
                if (view.isEmpty()) {
                    ready.completeExceptionally(
                            new AssertionError("Expected the real Workshop semantic view"));
                } else {
                    ready.complete(null);
                }
                release.thenRun(() -> {
                    if (!result.complete(view)) {
                        view.ifPresent(ProjectLanguageService.ReadOnlyView::close);
                    }
                });
            });
            return result;
        }
    }
}
