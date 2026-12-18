package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.*;
import static p.studio.app.StudioSourcePumpSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Orientation;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Region;
import javafx.scene.text.Text;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.preferences.RuntimeSettingsStore;
import p.studio.api.project.ProjectBundledSources;
import p.studio.api.project.ProjectCreationRequest;
import p.studio.api.project.ProjectFiles;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectReference;
import p.studio.api.project.ProjectTarget;
import p.studio.app.compiler.CompilerProjectBundledSources;
import p.studio.app.compiler.CompilerProjectSolution;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.KnownProjectsService;
import p.studio.core.project.ProjectAccessRegistry;
import p.studio.core.project.ProjectCatalogService;
import p.studio.core.project.ProjectFileTree;
import p.studio.core.project.ProjectLocalStudioSetupStore;
import p.studio.core.project.ProjectLocalStudioStateStore;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.core.session.LspLifecyclePort;
import p.studio.ui.javafx.appearance.Theme;
import p.studio.ui.javafx.i18n.StudioLanguage;

@Tag("integration")
class StudioFileNavigatorDesktopTest extends StudioDesktopWindowSupport {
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
    void codeTreePreferencesRestorePerProjectAndFlushOnClose() throws Exception {
        final var mapper = new ObjectMapper();
        final var setups = new ProjectLocalStudioSetupStore(mapper);
        final var states = new ProjectLocalStudioStateStore(mapper);
        final var catalog =
                new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        final var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        final var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        final var runtimes =
                new RuntimeSettingsStore() {
                    public String load() {
                        return null;
                    }

                    public void save(String value) {}
                };
        final var first = createExpansionProject(catalog, "Expansion alpha");
        final var second = createExpansionProject(catalog, "Expansion beta");
        final var omitCore = new AtomicBoolean();
        final var lsp =
                new LspLifecyclePort() {
                    public void boot(ProjectReference ref) {}

                    public void shutdown(ProjectReference ref) {}
                };

        try (var operations = Executors.newSingleThreadExecutor();
                var sessions =
                        new DefaultProjectSessionFactory(
                                states,
                                setups,
                                lsp,
                                new ProjectAccessRegistry(),
                                new ExecutorOperationExecutor(operations),
                                p.studio.api.automation.AutomationConnectionLifecycle.none(),
                                p.studio.api.automation.AgentIntegrationPreparation.unavailable(),
                                ref -> Optional.of(new CompilerProjectSolution(ref)),
                                ref ->
                                        Optional.of(cancelled -> {
                                            var scanned =
                                                    new CompilerProjectBundledSources(ref)
                                                            .scan(cancelled);
                                            if (omitCore.get()
                                                    && ref.rootPath().equals(first.rootPath())) {
                                                return new ProjectBundledSources.Snapshot(
                                                        scanned.selection(),
                                                        scanned.roots().stream()
                                                                .filter(root ->
                                                                        root.family()
                                                                                == ProjectBundledSources
                                                                                        .Family.SDK)
                                                                .toList());
                                            }
                                            return scanned;
                                        }));
                var h = launch(catalog, known, setups, windows, runtimes, null, sessions)) {
            openCode(h, first);
            awaitExpansionControl(h, "solution");
            awaitExpansionControl(h, "dependencies");
            fx(() -> {
                assertEquals(
                        ProjectLocalStudioState.CodeTreeState.DEFAULT,
                        h.window.projectSession().projectLocalStudioState().codeTreeState());
                assertCollapsedBranches(expansionTree(h.stage, "code-sources-tree").getRoot());
                assertCollapsedBranches(
                        expansionTree(h.stage, "code-bundled-sources-tree").getRoot());
                return null;
            });
            capture(h.stage, "code-tree-first-open-collapsed-dark");
            fire(h.stage, "code-solution-expand-all");
            fire(h.stage, "code-dependencies-expand-all");
            fx(() -> {
                var stage = h.stage;
                var tree = expansionTree(stage, "code-sources-tree");
                assertTrue(expandedBranches(tree.getRoot()));
                assertTrue(
                        expandedBranches(
                                expansionTree(stage, "code-bundled-sources-tree").getRoot()));
                var solution =
                        h.window
                                .projectSession()
                                .projectLocalStudioState()
                                .codeTreeState()
                                .solution();
                var filter = (TextField) stage.getScene().lookup("#code-sources-filter");
                filter.setText("nested");
                ((Button) stage.getScene().lookup("#code-solution-collapse-all")).fire();
                assertFalse(tree.getRoot().getChildren().getFirst().isExpanded());
                assertEquals(
                        solution,
                        h.window
                                .projectSession()
                                .projectLocalStudioState()
                                .codeTreeState()
                                .solution());
                filter.clear();
                assertTrue(expandedBranches(tree.getRoot()));
                return null;
            });
            capture(h.stage, "code-tree-expansion-solution-dependencies-dark");

            fire(h.stage, "code-show-sources");
            awaitExpansionControl(h, "files");
            fx(() -> {
                assertCollapsedBranches(expansionTree(h.stage, "code-sources-tree").getRoot());
                return null;
            });
            capture(h.stage, "code-files-first-open-collapsed-dark");
            fire(h.stage, "code-files-expand-all");
            final var files =
                    fx(() -> {
                        var src =
                                fileRow(expansionTree(h.stage, "code-sources-tree"), "src")
                                        .getTreeItem();
                        var nested = src.getChildren().getFirst();
                        assertTrue(nested.isExpanded());
                        src.setExpanded(false);
                        assertTrue(nested.isExpanded());
                        return h.window
                                .projectSession()
                                .projectLocalStudioState()
                                .codeTreeState()
                                .files();
                    });
            assertTrue(files.contains("src/shape"));
            assertFalse(files.contains("src"));
            changeFilesAppearance(h, Theme.LIGHT, 1.5);
            changeFilesLanguage(h, StudioLanguage.PORTUGUESE);
            fx(() -> {
                var expand = (Button) h.stage.getScene().lookup("#code-files-expand-all");
                assertEquals("Abrir tudo", expand.getAccessibleText());
                assertTrue(expand.getTooltip().getText().contains("temporariamente"));
                return null;
            });
            capture(h.stage, "code-tree-expansion-files-light-150-pt");

            fire(h.stage, "code-show-solution");
            awaitExpansionControl(h, "solution");
            final var saved =
                    fx(() -> {
                        assertFalse(states.load(first).codeTreeState().solution().isEmpty());
                        ((Button) h.stage.getScene().lookup("#code-solution-collapse-all")).fire();
                        var latest =
                                h.window.projectSession().projectLocalStudioState().codeTreeState();
                        assertEquals(List.of(), latest.solution());
                        assertFalse(states.load(first).codeTreeState().solution().isEmpty());
                        h.window.requestCloseProject();
                        return latest;
                    });
            await(() -> fx(() -> h.window.projectSession() == null));
            assertEquals(saved, states.load(first).codeTreeState());
            assertEquals(files, saved.files());
            assertTrue(saved.dependencies().containsAll(List.of("family:SDK", "family:CORE")));

            openCode(h, second);
            awaitExpansionControl(h, "solution");
            awaitExpansionControl(h, "dependencies");
            fx(() -> {
                assertEquals(
                        ProjectLocalStudioState.CodeTreeState.DEFAULT,
                        h.window.projectSession().projectLocalStudioState().codeTreeState());
                assertCollapsedBranches(expansionTree(h.stage, "code-sources-tree").getRoot());
                assertCollapsedBranches(
                        expansionTree(h.stage, "code-bundled-sources-tree").getRoot());
                return null;
            });
            closeProject(h);
            assertEquals(
                    ProjectLocalStudioState.CodeTreeState.DEFAULT,
                    states.load(second).codeTreeState());

            omitCore.set(true);
            openCode(h, first);
            awaitExpansionControl(h, "solution");
            awaitExpansionControl(h, "dependencies");
            fx(() -> {
                var tree = expansionTree(h.stage, "code-bundled-sources-tree");
                assertTrue(tree.getRoot().getChildren().getFirst().isExpanded());
                assertTrue(tree.getRoot().getChildren().getLast().isLeaf());
                assertTrue(
                        expansionTree(h.stage, "code-sources-tree").getRoot().getChildren().stream()
                                .noneMatch(TreeItem::isExpanded));
                assertEquals(
                        saved, h.window.projectSession().projectLocalStudioState().codeTreeState());
                return null;
            });
            closeProject(h);
            assertEquals(saved, states.load(first).codeTreeState());

            omitCore.set(false);
            openCode(h, first);
            awaitExpansionControl(h, "dependencies");
            fire(h.stage, "code-show-sources");
            awaitExpansionControl(h, "files");
            fx(() -> {
                var src = fileRow(expansionTree(h.stage, "code-sources-tree"), "src").getTreeItem();
                assertFalse(src.isExpanded());
                assertTrue(src.getChildren().getFirst().isExpanded());
                assertTrue(
                        expansionTree(h.stage, "code-bundled-sources-tree")
                                .getRoot()
                                .getChildren()
                                .getLast()
                                .isExpanded());
                assertEquals(
                        saved, h.window.projectSession().projectLocalStudioState().codeTreeState());
                return null;
            });
        }
    }

    private static ProjectReference createExpansionProject(
            ProjectCatalogService catalog, String name) throws Exception {
        final var ref =
                catalog.createProject(
                        new ProjectCreationRequest(
                                name,
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        final var nested = Files.createDirectories(ref.rootPath().resolve("src/shape/nested"));
        Files.writeString(nested.resolve("sample.pbs"), "// source for expansion");
        return ref;
    }

    private static void awaitExpansionControl(Harness harness, String navigator) throws Exception {
        await(() ->
                fx(() ->
                        harness.stage.getScene().lookup("#code-" + navigator + "-expand-all")
                                        instanceof Button button
                                && !button.isDisabled()));
    }

    private static void assertCollapsedBranches(TreeItem<?> root) {
        for (final var child : root.getChildren()) {
            assertFalse(
                    child.isExpanded(),
                    "A branch without an expansion preference starts collapsed");
            assertCollapsedBranches(child);
        }
    }

    private static boolean expandedBranches(TreeItem<?> item) {
        return item.isLeaf()
                || item.isExpanded()
                        && item.getChildren().stream()
                                .allMatch(StudioFileNavigatorDesktopTest::expandedBranches);
    }

    @Test
    void unavailableDependenciesKeepsFilesRowsVisibleAtNarrowHighScale() throws Exception {
        try (var fixture =
                new StudioSourcePumpSupport(temporary)
                        .sourcePumpFixture(new ControlledSourceReader())) {
            var h = fixture.harness();
            openCode(h, fixture.first());
            var tree = showFilesForOpening(h);
            for (double scale : List.of(1.0, 1.5)) {
                changeFilesAppearance(h, Theme.LIGHT, scale);
                fx(() -> {
                    var scene = h.stage.getScene();
                    assertTrue(
                            ((ToggleButton) scene.lookup("#code-show-dependencies")).isSelected());
                    h.stage.setWidth(1250);
                    h.stage.setHeight(921);
                    ((SplitPane) scene.lookup("#code-split")).setDividerPosition(0, .15);
                    return null;
                });
                await(() ->
                        fx(() -> {
                            var scene = h.stage.getScene();
                            var dependencies =
                                    (TreeView<?>) scene.lookup("#code-bundled-sources-tree");
                            return dependencies != null
                                    && visibleInWindow(dependencies)
                                    && dependencies.getRoot() != null
                                    && dependencies.getRoot().getChildren().size() == 2
                                    && dependencies.getRoot().getChildren().stream()
                                            .allMatch(row ->
                                                    row.getValue()
                                                            .toString()
                                                            .contains("status=UNAVAILABLE"))
                                    && tree.getHeight() >= 32
                                    && tree.lookupAll(".tree-cell").stream()
                                            .filter(TreeCell.class::isInstance)
                                            .map(TreeCell.class::cast)
                                            .anyMatch(cell ->
                                                    !cell.isEmpty() && visibleInWindow(cell));
                        }));
                capture(
                        h.stage,
                        scale == 1.5
                                ? "qualification-dsc0142-dependencies-150"
                                : "qualification-dsc0142-dependencies-100");
                fx(() -> {
                    var split = (SplitPane) h.stage.getScene().lookup("#code-split");
                    var left = (Region) h.stage.getScene().lookup("#code-sidebar");
                    double effective = left.getWidth() / split.getWidth();
                    System.out.printf(
                            Locale.ROOT,
                            "Dependencies narrow qualification scale=%.2f requested=0.15 effective=%.4f sidebar=%.1f filesHeight=%.1f%n",
                            scale,
                            effective,
                            left.getWidth(),
                            tree.getHeight());
                    if (scale >= 1.5)
                        assertTrue(
                                effective > .15, "High-scale sidebar did not reserve extra width");
                    return null;
                });
            }
        }
    }

    @Test
    void codeFilesBrowseRefreshAndStayScopedToTheOpenProject() throws Exception {
        String longName =
                "a-managed-unavailable-file-with-a-name-that-overflows-the-filesystem-panel.png";
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Files first",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var second =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Files second",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var old = first.rootPath().resolve("src/obsolete.pbs");
        Files.writeString(old, "// obsolete");
        Files.writeString(first.rootPath().resolve("src/main.pbs"), "// keep");
        var asset = first.rootPath().resolve("assets/icon.png");
        Files.writeString(asset, "asset fixture");
        var manifest = first.rootPath().resolve("prometeu.json");
        byte[] manifestBefore = Files.readAllBytes(manifest);
        Files.writeString(first.rootPath().resolve("cartridge/manifest.json"), "{}");
        Files.writeString(
                Files.createDirectories(first.rootPath().resolve("docs")).resolve("guide.md"),
                "# Guide");
        Files.writeString(first.rootPath().resolve("build/generated.pbx"), "generated fixture");
        Files.writeString(second.rootPath().resolve("src/only-second.pbs"), "// second");
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        RuntimeSettingsStore runtimes =
                new RuntimeSettingsStore() {
                    public String load() {
                        return null;
                    }

                    public void save(String path) {}
                };
        var holdNext = new AtomicBoolean();
        var failNext = new AtomicBoolean();
        var priorCancel = new AtomicReference<BooleanSupplier>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var returned = new CountDownLatch(1);
        try (var h =
                harness(
                        catalog,
                        known,
                        setups,
                        windows,
                        runtimes,
                        null,
                        ref ->
                                Optional.of(cancelled -> {
                                    assertFalse(Platform.isFxApplicationThread());
                                    if (failNext.compareAndSet(true, false)) {
                                        throw new java.io.IOException(
                                                "Test source scan unavailable");
                                    }
                                    var actual =
                                            new ProjectFileTree(ref.rootPath()).scan(cancelled);
                                    if (ref.rootPath().equals(first.rootPath())
                                            && holdNext.compareAndSet(true, false)) {
                                        priorCancel.set(cancelled);
                                        started.countDown();
                                        try {
                                            if (!release.await(10, TimeUnit.SECONDS)) {
                                                throw new java.io.IOException(
                                                        "Test did not release the older scan");
                                            }
                                        } catch (InterruptedException interrupted) {
                                            Thread.currentThread().interrupt();
                                            throw new java.io.IOException(interrupted);
                                        }
                                        returned.countDown();
                                    }
                                    return actual.stream()
                                            .map(entry ->
                                                    entry.relativePath().equals("assets")
                                                            ? assetsWithUnavailableEntries(
                                                                    entry, longName)
                                                            : entry)
                                            .toList();
                                }))) {
            try {
                open(h, first);
                showCodeDividers(h.stage);
                await(() ->
                        fx(() ->
                                h.stage.getScene().lookup("#code-sources-tree")
                                                instanceof TreeView<?> tree
                                        && tree.getRoot() != null
                                        && tree.getRoot().getChildren().size() == 6));
                var scene = fx(h.stage::getScene);
                var tree = fx(() -> (TreeView<?>) scene.lookup("#code-sources-tree"));
                var filter = fx(() -> (TextField) scene.lookup("#code-sources-filter"));
                var canvas = fx(() -> scene.lookup("#code-canvas"));
                var logs = fx(() -> scene.lookup("#code-logs-scroll"));
                assertNotNull(logs);
                var layout =
                        fx(() -> h.window.projectSession().projectLocalStudioState().codeLayout());
                fx(() -> {
                    assertNull(scene.lookup("#code-file-selection"));
                    assertEquals("Files", codeFooter(scene).getText());
                    tree.getRoot().getChildren().get(0).setExpanded(true);
                    tree.getSelectionModel().select(0);
                    assertEquals(
                            "assets · Folder · Managed by Studio, read only in Code",
                            codeFooter(scene).getText());
                    tree.getSelectionModel().select(1);
                    assertEquals(
                            "assets/icon.png · File · Managed by Studio, read only in Code",
                            codeFooter(scene).getAccessibleText());
                    var folderGlyphs = fileRowGlyphs(tree, "assets");
                    var iconGlyphs = fileRowGlyphs(tree, "icon.png");
                    assertEquals(3, folderGlyphs.size());
                    assertEquals(2, iconGlyphs.size());
                    assertEquals(
                            List.of("error", "read-only"),
                            visibleStatuses(fileRow(tree, "assets")));
                    var folder = fileRow(tree, "assets");
                    assertTrue(folder.getTooltip().getText().contains("Descendant errors: 2"));
                    assertFalse(folder.getAccessibleText().contains("This entry has an error"));
                    filter.setText("icon.png");
                    assertTrue(
                            fileRow(tree, "assets")
                                    .getAccessibleText()
                                    .contains("Descendant errors: 2"));
                    assertFalse(hasSourceRow(tree, "unavailable.png"));
                    filter.clear();
                    tree.getSelectionModel().select(1);
                    assertEquals(1, folderGlyphs.stream().filter(iconGlyphs::contains).count());
                    assertEquals(
                            codeFooter(scene).getAccessibleText(),
                            codeFooter(scene).getTooltip().getText());
                    assertEquals(2, footerGlyphs(scene).size());
                    assertNotSame(
                            fileRow(tree, "icon.png").getGraphic(), codeFooter(scene).getGraphic());
                    return null;
                });
                capture(h.stage, "code-project-files-tree");
                fx(() -> {
                    tree.getSelectionModel().select(2);
                    assertEquals(
                            "assets/unavailable.png · File · Managed by Studio, read only in Code · Branch unavailable (Entry unavailable)",
                            codeFooter(scene).getAccessibleText());
                    var unavailable = fileRow(tree, "unavailable.png");
                    assertTrue(
                            unavailable
                                    .getAccessibleText()
                                    .contains("Managed by Studio, read only in Code"));
                    assertTrue(
                            unavailable
                                    .getTooltip()
                                    .getText()
                                    .contains(
                                            "This entry has an error: Branch unavailable (Entry unavailable)"));
                    assertFalse(unavailable.getAccessibleText().contains("Descendant errors"));
                    assertEquals(List.of("error", "read-only"), visibleStatuses(unavailable));
                    var glyphs = fileRowGlyphs(tree, "unavailable.png");
                    assertEquals(3, glyphs.size());
                    assertTrue(glyphs.containsAll(fileRowGlyphs(tree, "icon.png")));
                    assertEquals(3, footerGlyphs(scene).size());
                    return null;
                });
                capture(h.stage, "code-project-files-managed-error");
                fx(() -> {
                    var split = (SplitPane) scene.lookup("#code-split");
                    double[] original = split.getDividerPositions();
                    var assets = tree.getRoot().getChildren().getFirst();
                    var nested = assets.getChildren().getLast();
                    nested.setExpanded(true);
                    try {
                        split.setDividerPosition(0, .30);
                        double wideRight = assertFilesystemRowLayout(tree, longName, 1);
                        split.setDividerPosition(0, .15);
                        double narrowRight = assertFilesystemRowLayout(tree, longName, 1);
                        assertTrue(narrowRight < wideRight);
                        var name = (Label) fileRow(tree, longName).lookup(".code-file-name");
                        assertEquals(longName, name.getText());
                        String renderedName = ((Text) name.lookup(".text")).getText();
                        assertTrue(
                                renderedName.endsWith("…"),
                                () -> "Expected truncated name, got: " + renderedName);
                        assertTrue(
                                fileRow(tree, longName).getTooltip().getText().contains(longName));
                        writeCapture(
                                h.stage,
                                "code-project-files-narrow-statuses",
                                scene.snapshot(null));
                    } finally {
                        nested.setExpanded(false);
                        split.setDividerPositions(original);
                    }
                    return null;
                });
                changeFilesAppearance(h, Theme.LIGHT, 1.5);
                fx(() -> {
                    var split = (SplitPane) scene.lookup("#code-split");
                    var dependencies = (ToggleButton) scene.lookup("#code-show-dependencies");
                    double[] original = split.getDividerPositions();
                    var assets = tree.getRoot().getChildren().getFirst();
                    var nested = assets.getChildren().getLast();
                    assertTrue(dependencies.isSelected());
                    double originalWidth = h.stage.getWidth();
                    double originalHeight = h.stage.getHeight();
                    h.stage.setWidth(1250);
                    h.stage.setHeight(921);
                    assets.setExpanded(true);
                    nested.setExpanded(true);
                    try {
                        split.setDividerPosition(0, .15);
                        tree.scrollTo(0);
                        scene.getRoot().applyCss();
                        scene.getRoot().layout();
                        writeCapture(
                                h.stage,
                                "code-project-files-narrow-statuses-light-150",
                                scene.snapshot(null));
                        assertTrue(
                                tree.getHeight() > Math.max(1, tree.getFixedCellSize()),
                                "Files rows require a positive viewport");
                        assertFilesystemRowLayout(tree, longName, 1.5);
                    } finally {
                        nested.setExpanded(false);
                        h.stage.setWidth(originalWidth);
                        h.stage.setHeight(originalHeight);
                        split.setDividerPositions(original);
                    }
                    return null;
                });
                changeFilesAppearance(h, Theme.DARK, 1);
                changeFilesLanguage(h, StudioLanguage.PORTUGUESE);
                assertEquals(
                        "assets/unavailable.png · Arquivo · Gerenciado pelo Studio, somente leitura em Código · Ramo indisponível (Sem acesso à entrada)",
                        fx(() -> codeFooter(scene).getAccessibleText()));
                changeFilesLanguage(h, StudioLanguage.ENGLISH);
                fx(() -> {
                    filter.setText("build/generated.pbx");
                    assertTrue(tree.getRoot().getChildren().isEmpty());
                    assertEquals("Files", codeFooter(scene).getText());
                    filter.setText("src/obsolete.pbs");
                    assertEquals(1, tree.getRoot().getChildren().size());
                    tree.getSelectionModel().select(1);
                    assertEquals("src/obsolete.pbs · File", codeFooter(scene).getAccessibleText());
                    assertEquals(1, fileRowGlyphs(tree, "obsolete.pbs").size());
                    tree.fireEvent(
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.ENTER,
                                    false,
                                    false,
                                    false,
                                    false));
                    assertSame(canvas, scene.lookup("#code-canvas"));
                    assertNotNull(scene.lookup("#code-documents-notice"));
                    return null;
                });
                Files.delete(old);
                Files.writeString(first.rootPath().resolve("src/added.barrel"), "// added");
                fx(() -> {
                    filter.fireEvent(
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.F5,
                                    false,
                                    false,
                                    false,
                                    false));
                    return null;
                });
                await(() -> fx(() -> tree.getRoot().getChildren().isEmpty()));
                fx(() -> {
                    assertEquals("Files", codeFooter(scene).getText());
                    filter.setText("src/added.barrel");
                    tree.getSelectionModel().select(1);
                    assertEquals("src/added.barrel · File", codeFooter(scene).getAccessibleText());
                    return null;
                });
                capture(h.stage, "code-project-files");
                fire(h.stage, "code-show-solution");
                assertNull(fx(() -> scene.lookup("#code-sources-tree")));
                assertTrue(
                        fx(() ->
                                scene.lookup("#code-sources-notice")
                                        .getAccessibleText()
                                        .contains("Solution grouping")));
                assertNotNull(fx(() -> scene.lookup("#code-bundled-sources-tree")));
                assertEquals("Solution is unavailable", fx(() -> codeFooter(scene).getText()));
                fire(h.stage, "code-show-sources");
                assertEquals("src/added.barrel · File", fx(() -> codeFooter(scene).getText()));
                assertSame(tree, fx(() -> scene.lookup("#code-sources-tree")));
                assertSame(canvas, fx(() -> scene.lookup("#code-canvas")));
                assertSame(logs, fx(() -> scene.lookup("#code-logs-scroll")));
                assertEquals(
                        layout,
                        fx(() -> h.window.projectSession().projectLocalStudioState().codeLayout()));
                assertEquals("// keep", Files.readString(first.rootPath().resolve("src/main.pbs")));
                assertEquals("asset fixture", Files.readString(asset));
                assertArrayEquals(manifestBefore, Files.readAllBytes(manifest));

                failNext.set(true);
                fire(h.stage, "code-files-refresh");
                await(() ->
                        fx(() ->
                                codeFooter(scene)
                                        .getText()
                                        .contains("Sources could not be shown")));
                assertNull(fx(() -> scene.lookup("#code-sources-tree")));
                assertFalse(
                        fx(() -> codeFooter(scene).getAccessibleText().contains("added.barrel")));
                fire(h.stage, "code-files-refresh");
                await(() -> fx(() -> scene.lookup("#code-sources-tree") == tree));

                holdNext.set(true);
                fire(h.stage, "code-files-refresh");
                assertTrue(started.await(5, TimeUnit.SECONDS));
                closeProject(h);
                assertTrue(priorCancel.get().getAsBoolean());
                open(h, second);
                showCodeDividers(h.stage);
                await(() ->
                        fx(() ->
                                h.stage.getScene().lookup("#code-sources-tree")
                                                instanceof TreeView<?> next
                                        && next.getRoot() != null
                                        && next != tree));
                release.countDown();
                assertTrue(returned.await(5, TimeUnit.SECONDS));
                capture(h.stage, "code-project-files-second");
                fx(() -> {
                    var newScene = h.stage.getScene();
                    var next = (TreeView<?>) newScene.lookup("#code-sources-tree");
                    var nextFilter = (TextField) newScene.lookup("#code-sources-filter");
                    nextFilter.setText("src/only-second.pbs");
                    next.getSelectionModel().select(1);
                    assertEquals(
                            "src/only-second.pbs · File", codeFooter(newScene).getAccessibleText());
                    nextFilter.setText("src/added.barrel");
                    assertTrue(next.getRoot().getChildren().isEmpty());
                    assertEquals("Files", codeFooter(newScene).getText());
                    return null;
                });
            } finally {
                release.countDown();
            }
        }
    }

    private static ProjectFiles.Entry assetsWithUnavailableEntries(
            ProjectFiles.Entry assets, String longName) {
        var children = new ArrayList<>(assets.children());
        children.add(
                new ProjectFiles.Entry(
                        "unavailable.png",
                        "assets/unavailable.png",
                        ProjectFiles.Kind.FILE,
                        true,
                        true,
                        List.of()));
        var nestedFiles = new ArrayList<ProjectFiles.Entry>();
        nestedFiles.add(
                new ProjectFiles.Entry(
                        longName,
                        "assets/nested/" + longName,
                        ProjectFiles.Kind.FILE,
                        true,
                        true,
                        List.of()));
        for (int i = 0; i < 30; i++) {
            String name = "fixture-" + i + ".png";
            nestedFiles.add(
                    new ProjectFiles.Entry(
                            name,
                            "assets/nested/" + name,
                            ProjectFiles.Kind.FILE,
                            false,
                            true,
                            List.of()));
        }
        children.add(
                new ProjectFiles.Entry(
                        "nested",
                        "assets/nested",
                        ProjectFiles.Kind.DIRECTORY,
                        false,
                        true,
                        nestedFiles));
        return new ProjectFiles.Entry(
                assets.name(),
                assets.relativePath(),
                assets.kind(),
                assets.unreadable(),
                assets.studioManaged(),
                children);
    }

    private static double assertFilesystemRowLayout(
            TreeView<?> tree, String longName, double scale) {
        var folder = visibleFileRowGlyphs(fileRow(tree, "assets"));
        var file = visibleFileRowGlyphs(fileRow(tree, "icon.png"));
        var unavailable = fileRow(tree, longName);
        var unavailableGlyphs = visibleFileRowGlyphs(unavailable);
        assertEquals(3, folder.size());
        assertEquals(2, file.size());
        assertEquals(3, unavailableGlyphs.size());
        var clip = tree.lookup(".clipped-container");
        Bounds viewport = clip.localToScene(clip.getClip().getBoundsInParent());
        assertTrue(
                tree.lookupAll(".scroll-bar").stream()
                        .filter(ScrollBar.class::isInstance)
                        .map(ScrollBar.class::cast)
                        .anyMatch(bar ->
                                bar.isVisible() && bar.getOrientation() == Orientation.VERTICAL));

        final var parent = fileRow(tree, "assets");
        final var branch = fileRow(tree, "nested");
        final var leaf = fileRow(tree, "icon.png");
        final var disclosure = branch.lookup(".code-tree-disclosure");
        assertNotNull(disclosure);
        assertEquals(left(parent.lookup(".code-tree-type")), left(disclosure), 1);
        assertEquals(
                left(branch.lookup(".code-tree-type")), left(leaf.lookup(".code-tree-type")), 1);
        assertEquals(
                left(branch.lookup(".code-file-name")), left(leaf.lookup(".code-file-name")), 1);
        assertNull(leaf.lookup(".code-tree-disclosure"));
        assertTrue(folder.getFirst().getMinX() < file.getFirst().getMinX());
        Bounds type = unavailableGlyphs.getFirst();
        assertTrue(file.getFirst().getMinX() < type.getMinX());
        var name = unavailable.lookup(".code-file-name");
        Bounds label = name.localToScene(name.getLayoutBounds());
        Bounds error = unavailableGlyphs.get(1);
        Bounds lock = unavailableGlyphs.getLast();
        assertTrue(
                type.getMaxX() < label.getMinX(),
                () -> "Type bounds " + type + " overlap label " + label);
        assertTrue(
                label.getMaxX() < error.getMinX(),
                () -> "Label bounds " + label + " overlap error " + error);
        assertTrue(
                error.getMaxX() < lock.getMinX(),
                () -> "Error bounds " + error + " overlap lock " + lock);
        assertEquals(List.of("error", "read-only"), visibleStatuses(unavailable));
        double right = lock.getMaxX();
        assertEquals(right, folder.getLast().getMaxX(), 4 * scale);
        assertEquals(right, file.getLast().getMaxX(), 4 * scale);
        assertTrue(right <= viewport.getMaxX());
        assertTrue(viewport.getMaxX() - right < 12 * scale);
        assertTrue(error.getMinY() >= viewport.getMinY() && error.getMaxY() <= viewport.getMaxY());
        return right;
    }

    private static List<Bounds> visibleFileRowGlyphs(TreeCell<?> row) {
        return visibleFileGlyphs(row)
                .map(glyph -> glyph.localToScene(glyph.getBoundsInLocal()))
                .sorted(Comparator.comparingDouble(Bounds::getMinX))
                .toList();
    }
}
