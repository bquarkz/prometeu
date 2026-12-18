package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;
import static p.studio.app.StudioProjectNavigatorSupport.showCodeDividers;
import static p.studio.app.StudioSourcePumpSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.core.project.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.window.*;

/** Project workspace layout and log desktop scenarios. */
@Tag("integration")
final class StudioCodeWorkspaceDesktopTest extends StudioDesktopWindowSupport {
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
    void codeWorkspaceBelongsToTheOpenProjectWindow() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Code window",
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
                                "Another code window",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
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
        Path source = first.rootPath().resolve("src/probe.pbs");
        Files.createDirectories(source.getParent());
        Files.writeString(source, "// untouched");
        var manifest = first.rootPath().resolve("prometeu.json");
        var before = Files.readString(manifest);
        var generated = first.rootPath().resolve(".workspace");
        List<Path> workspaceBefore;
        try (var entries = Files.walk(generated)) {
            workspaceBefore = entries.sorted().toList();
        }
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            assertNull(fx(() -> h.window.launcherStage().getScene().lookup("#code-workspace")));
            open(h, first);
            fx(() -> {
                final var tabs = (TabPane) h.stage.getScene().lookup("#project-tabs");
                tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
                return null;
            });
            await(() ->
                    fx(() ->
                            codeFooter(h.stage.getScene())
                                    .getText()
                                    .equals("Files · Sources unavailable")));
            var original =
                    fx(() -> {
                        var tabs = (TabPane) h.stage.getScene().lookup("#project-tabs");
                        var code = tabWithId(tabs, "code-tab");
                        assertEquals("CODE", code.getUserData());
                        for (String id :
                                List.of(
                                        "code-tab",
                                        "arenas-tab",
                                        "prefabs-tab",
                                        "ai-tab",
                                        "gameplay-tab",
                                        "code-tab")) {
                            var tab = tabWithId(tabs, id);
                            tabs.getSelectionModel().select(tab);
                            assertSame(tab, tabs.getSelectionModel().getSelectedItem());
                        }
                        assertSame(code.getContent(), h.stage.getScene().lookup("#code-workspace"));
                        var workspace = code.getContent();
                        var canvas = workspace.lookup("#code-canvas");
                        assertNotNull(workspace.lookup("#code-sources-notice"));
                        assertNotNull(workspace.lookup("#code-documents-notice"));
                        assertEquals(
                                2,
                                ((TreeView<?>) workspace.lookup("#code-bundled-sources-tree"))
                                        .getRoot()
                                        .getChildren()
                                        .size());
                        assertEquals(
                                "Files · Sources unavailable",
                                codeFooter(h.stage.getScene()).getText());
                        assertCentralToolbar(h.stage.getScene(), false);
                        var commands = workspace.lookup("#code-command-bar");
                        for (String name :
                                List.of(
                                        "open",
                                        "save",
                                        "saveAll",
                                        "copy",
                                        "paste",
                                        "clipboard",
                                        "format",
                                        "debug")) {
                            var button = (Button) commands.lookup("#code-command-" + name);
                            assertNotNull(button, name);
                            assertTrue(button.isDisabled(), name);
                            assertTrue(button.getText().isEmpty(), name);
                            assertNotNull(button.getGraphic(), name);
                            String help =
                                    switch (name) {
                                        case "save" -> "Ctrl+S";
                                        case "saveAll" -> "Ctrl+Shift+S";
                                        default -> "currently unavailable";
                                    };
                            assertTrue(button.getTooltip().getText().contains(help), name);
                        }
                        var columns = (SplitPane) workspace.lookup("#code-split");
                        var left = (SplitPane) workspace.lookup("#code-sidebar");
                        var editor = columns.getItems().get(1);
                        var files = (ToggleButton) workspace.lookup("#code-show-sources");
                        var dependencies =
                                (ToggleButton) workspace.lookup("#code-show-dependencies");
                        files.fire();
                        assertEquals(
                                List.of("code-dependencies-panel"),
                                left.getItems().stream().map(Node::getId).toList());
                        dependencies.fire();
                        assertEquals(List.of(editor), columns.getItems());
                        assertNotNull(workspace.lookup("#code-left-rail"));
                        assertNotNull(workspace.lookup("#code-right-rail"));
                        files.fire();
                        dependencies.fire();
                        assertEquals(
                                List.of("code-sources-panel", "code-dependencies-panel"),
                                left.getItems().stream().map(Node::getId).toList());
                        ((ToggleButton) workspace.lookup("#code-show-right-top")).fire();
                        ((ToggleButton) workspace.lookup("#code-show-right-bottom")).fire();
                        var right = (SplitPane) columns.getItems().getLast();
                        assertEquals(
                                List.of("code-right-top", "code-right-bottom"),
                                right.getItems().stream().map(Node::getId).toList());
                        ((ToggleButton) workspace.lookup("#code-show-right-top")).fire();
                        assertEquals(
                                List.of("code-right-bottom"),
                                right.getItems().stream().map(Node::getId).toList());
                        ((ToggleButton) workspace.lookup("#code-show-right-bottom")).fire();
                        assertFalse(columns.getItems().contains(right));
                        assertSame(canvas, workspace.lookup("#code-canvas"));
                        return code.getContent();
                    });
            capture(h.stage, "code-project-unavailable");
            fx(() -> {
                h.window.openPreferences();
                return null;
            });
            Stage preferences = settings();
            fx(() -> {
                ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select"))
                        .setValue(Theme.LIGHT);
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.PORTUGUESE);
                selectLayoutFixtureScale(preferences, 2.0);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> !preferences.isShowing()));
            fx(() -> {
                h.stage.setWidth(680);
                h.stage.setHeight(480);
                var scene = h.stage.getScene();
                var sidebarButton = (ToggleButton) scene.lookup("#code-show-dependencies");
                assertTrue(sidebarButton.isSelected());
                assertEquals("Dependências", sidebarButton.getAccessibleText());
                assertEquals("Dependências", sidebarButton.getTooltip().getText());
                assertEquals(
                        2,
                        ((TreeView<?>) scene.lookup("#code-bundled-sources-tree"))
                                .getRoot()
                                .getChildren()
                                .size());
                return null;
            });
            capture(h.stage, "code-project-unavailable-light-pt-compact");
            fx(() -> {
                var scene = h.stage.getScene();
                var columns = (SplitPane) scene.lookup("#code-split");
                assertEquals(
                        .15,
                        columns.getDividerPositions()[0],
                        .02,
                        "Compact Code uses the 15% default too");
                dragCodeDivider(h.stage, "code-split", 0, .43);
                return null;
            });
            fx(() -> {
                var scene = h.stage.getScene();
                var scroll = (ScrollPane) scene.lookup("#ai-tab-page");
                assertTrue(
                        scroll.getContent().getLayoutBounds().getHeight()
                                > scroll.getViewportBounds().getHeight(),
                        "A compact 200% window must give Code vertical scrolling");
                {
                    var detail =
                            (Label)
                                    scene.lookup("#code-documents-notice")
                                            .lookup(".code-notice-detail");
                    var bounds = detail.localToScene(detail.getLayoutBounds());
                    assertTrue(bounds.getWidth() > 0 && bounds.getHeight() > 0);
                    assertTrue(bounds.getMaxX() <= scene.getWidth() + 1);
                    assertTrue(detail.getText().contains("ainda não está ativa"));
                    var renderedText = (javafx.scene.text.Text) detail.lookup(".text");
                    assertEquals(
                            detail.getText(),
                            renderedText.getText(),
                            "The label skin must retain the complete bound text");
                    assertTrue(
                            detail.getHeight() + 1 >= detail.prefHeight(detail.getWidth()),
                            "Wrapping must retain the full notice text without ellipsis");
                }
                assertTrue(scene.lookup("#studio-footer-bar").isVisible());
                return null;
            });
            captureCodeNoticeLine(
                    h.stage,
                    "code-documents-notice",
                    false,
                    "code-project-unavailable-light-pt-compact-scrolled");
            captureCodeNoticeLine(
                    h.stage,
                    "code-documents-notice",
                    true,
                    "code-project-unavailable-light-pt-compact-end");
            closeProject(h);
            assertNull(fx(() -> original.getScene()));
            assertEquals("// untouched", Files.readString(source));
            assertEquals(before, Files.readString(manifest));
            try (var entries = Files.walk(generated)) {
                assertEquals(workspaceBefore, entries.sorted().toList());
            }
            open(h, second);
            fx(() -> {
                var tabs = (TabPane) h.stage.getScene().lookup("#project-tabs");
                var code = tabWithId(tabs, "code-tab");
                tabs.getSelectionModel().select(code);
                assertNotSame(original, code.getContent());
                return null;
            });
        }
    }

    @Test
    void codeLayoutPersistsAllAdjustableDividersPerProject() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Code layout alpha",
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
                                "Code layout beta",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var store = new ProjectLocalStudioStateStore(mapper);
        RuntimeSettingsStore runtimes =
                new RuntimeSettingsStore() {
                    public String load() {
                        return null;
                    }

                    public void save(String path) {}
                };
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, first);
            showCodeDividers(h.stage);
            assertRenderedCodeLayout(ProjectLocalStudioState.CodeLayout.DEFAULT, h.stage);
            capture(h.stage, "code-project-layout-default");

            var firstLayout =
                    fx(() -> {
                        dragCodeDivider(h.stage, "code-split", 0, .25);
                        assertEquals(
                                .15,
                                h.window
                                        .projectSession()
                                        .projectLocalStudioState()
                                        .codeLayout()
                                        .rightWidth(),
                                0);
                        dragCodeDivider(h.stage, "code-split", 1, .77);
                        dragCodeDivider(h.stage, "code-sidebar", 0, .59);
                        dragCodeDivider(h.stage, "code-right-sidebar", 0, .63);
                        dragCodeDivider(h.stage, "code-editor-dock", 0, .63);
                        dragCodeDivider(h.stage, "code-lower-dock", 0, .43);
                        double lower =
                                h.window
                                        .projectSession()
                                        .projectLocalStudioState()
                                        .codeLayout()
                                        .lowerDivider();
                        dragCodeDivider(h.stage, "code-analysis-panel", 0, .38);
                        assertEquals(
                                lower,
                                h.window
                                        .projectSession()
                                        .projectLocalStudioState()
                                        .codeLayout()
                                        .lowerDivider(),
                                0);
                        dragCodeDivider(h.stage, "code-problems-dock", 0, .66);
                        assertEquals(
                                lower,
                                h.window
                                        .projectSession()
                                        .projectLocalStudioState()
                                        .codeLayout()
                                        .lowerDivider(),
                                0);
                        return h.window.projectSession().projectLocalStudioState().codeLayout();
                    });
            assertCodeLayoutNear(
                    new ProjectLocalStudioState.CodeLayout(.25, .23, .59, .63, .63, .43, .38, .66),
                    firstLayout,
                    .04);
            await(() -> firstLayout.equals(store.load(first).codeLayout()));
            fx(() -> {
                h.stage.setWidth(680);
                h.stage.setHeight(480);
                h.stage.getScene().getRoot().layout();
                for (String view :
                        List.of(
                                "sources",
                                "dependencies",
                                "right-top",
                                "right-bottom",
                                "analysis",
                                "logs",
                                "problems")) {
                    ((ToggleButton) h.stage.getScene().lookup("#code-show-" + view)).fire();
                }
                assertEquals(
                        firstLayout,
                        h.window.projectSession().projectLocalStudioState().codeLayout(),
                        "Window constraints and removed docks are not divider gestures");
                return null;
            });
            closeProject(h);
            assertEquals(firstLayout, store.load(first).codeLayout());
            open(h, first);
            fx(() -> {
                h.stage.setWidth(1250);
                h.stage.setHeight(960);
                return null;
            });
            // A reopened project starts at the saved compact width before the native resize
            // settles.
            await(() ->
                    fx(() ->
                            h.stage.getScene().getWidth() >= 1200
                                    && h.stage.getScene().getHeight() >= 850));
            showCodeDividers(h.stage);
            try {
                await(() ->
                        fx(() -> {
                            final var columns =
                                    (SplitPane) h.stage.getScene().lookup("#code-split");
                            return Math.abs(
                                            firstLayout.leftWidth()
                                                    - columns.getDividerPositions()[0])
                                    <= .035;
                        }));
            } catch (AssertionError timeout) {
                final var rendered =
                        fx(() -> {
                            final var scene = h.stage.getScene();
                            final var columns = (SplitPane) scene.lookup("#code-split");
                            return "scene "
                                    + scene.getWidth()
                                    + "×"
                                    + scene.getHeight()
                                    + ", panel "
                                    + columns.getWidth()
                                    + "×"
                                    + columns.getHeight()
                                    + " with dividers "
                                    + Arrays.toString(columns.getDividerPositions());
                        });
                throw new AssertionError(
                        "Saved Code layout did not return after reopening at desktop size: "
                                + rendered,
                        timeout);
            }
            assertRenderedCodeLayout(firstLayout, h.stage);
            capture(h.stage, "code-project-layout-restored");
            closeProject(h);

            open(h, second);
            showCodeDividers(h.stage);
            assertRenderedCodeLayout(ProjectLocalStudioState.CodeLayout.DEFAULT, h.stage);
            var secondLayout =
                    fx(() -> {
                        dragCodeDivider(h.stage, "code-split", 1, .81);
                        dragCodeDivider(h.stage, "code-analysis-panel", 0, .61);
                        dragCodeDivider(h.stage, "code-problems-dock", 0, .52);
                        var preferred =
                                h.window.projectSession().projectLocalStudioState().codeLayout();
                        var workspace = h.stage.getScene().lookup("#code-workspace");
                        assertEquals(.19, preferred.rightWidth(), .02);
                        assertEquals(.15, preferred.leftWidth(), 0);
                        assertEquals(.61, preferred.stackMemoryDivider(), .02);
                        assertEquals(.52, preferred.problemsDivider(), .02);
                        h.window.requestCloseProject();
                        assertTrue(
                                workspace.isDisabled(),
                                "Closing disables new divider gestures before the save");
                        return preferred;
                    });
            await(() ->
                    fx(() ->
                            h.window.projectSession() == null
                                    && h.window.launcherStage().isShowing()));
            assertEquals(
                    secondLayout,
                    store.load(second).codeLayout(),
                    "Close saves a gesture before autosave fires");
            assertEquals(firstLayout, store.load(first).codeLayout());
            open(h, second);
            showCodeDividers(h.stage);
            assertRenderedCodeLayout(secondLayout, h.stage);
        }
    }

    @Test
    void codeAndGameplayShowTheSameProjectLogsWithIndependentFilters() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Shared logs",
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
                                "Separate logs",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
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
        try (var h = harness(catalog, known, setups, windows, runtimes)) {
            open(h, first);
            var execution = fx(() -> h.window.projectSession().executionSession());
            execution.appendRuntimeLog(ExecutionLogSeverity.INFO, "retained first message");
            execution.appendRuntimeLog(ExecutionLogSeverity.WARN, "different message");
            var gameplayTable =
                    fx(() -> {
                        var scene = h.stage.getScene();
                        var table = (TableView<?>) scene.lookup("#execution-log-table");
                        assertNotNull(table);
                        assertNull(scene.lookup("#code-execution-logs"));
                        return table;
                    });
            await(() ->
                    fx(() ->
                            logMessages(gameplayTable)
                                    .equals(
                                            List.of(
                                                    "retained first message",
                                                    "different message"))));
            fx(() -> {
                h.stage.setWidth(1250);
                h.stage.setHeight(960);
                var scene = h.stage.getScene();
                var tabs = (TabPane) scene.lookup("#project-tabs");
                tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
                ((ToggleButton) scene.lookup("#code-show-analysis")).fire();
                return null;
            });
            fire(h.stage, "code-show-logs");
            await(() ->
                    fx(() -> {
                        var root = h.stage.getScene().getRoot();
                        root.applyCss();
                        root.layout();
                        return root.lookup("#code-execution-log-table") != null;
                    }));
            var codeTable =
                    fx(() -> {
                        var scene = h.stage.getScene();
                        var game =
                                tabWithId((TabPane) scene.lookup("#project-tabs"), "gameplay-tab")
                                        .getContent();
                        var gameConsole = game.lookup("#execution-logs");
                        var codeConsole = scene.lookup("#code-execution-logs");
                        assertNotNull(gameConsole);
                        assertNotNull(codeConsole);
                        assertNotSame(gameConsole, codeConsole);
                        assertSame(gameConsole.getClass(), codeConsole.getClass());
                        assertSame(
                                codeConsole,
                                ((ScrollPane) scene.lookup("#code-logs-scroll")).getContent());
                        return (TableView<?>) codeConsole.lookup("#code-execution-log-table");
                    });
            await(() -> fx(() -> logMessages(codeTable).equals(logMessages(gameplayTable))));
            capture(h.stage, "code-shared-logs-and-analysis");
            fx(() -> {
                codeTable.scrollToColumnIndex(4);
                return null;
            });
            captureLogTable(h.stage, "code-logs-scroll", codeTable, "code-shared-logs-table");
            fx(() -> {
                var scene = h.stage.getScene();
                var analysis = (SplitPane) scene.lookup("#code-analysis-panel");
                assertEquals(
                        List.of("code-stack-panel", "code-memory-panel"),
                        analysis.getItems().stream().map(Node::getId).toList());
                var tabs = (TabPane) scene.lookup("#project-tabs");
                tabs.getSelectionModel().select(tabWithId(tabs, "gameplay-tab"));
                return null;
            });
            captureLogTable(
                    h.stage,
                    "gameplay-execution-panel",
                    gameplayTable,
                    "gameplay-shared-logs-table");
            fx(() -> {
                var scene = h.stage.getScene();
                var tabs = (TabPane) scene.lookup("#project-tabs");
                tabs.getSelectionModel().select(tabWithId(tabs, "code-tab"));
                ((TextField) scene.lookup("#code-execution-log-search")).setText("retained");
                return null;
            });
            await(() -> fx(() -> logMessages(codeTable).equals(List.of("retained first message"))));
            assertEquals(
                    List.of("retained first message", "different message"),
                    fx(() -> logMessages(gameplayTable)));
            fire(h.stage, "code-show-logs");
            assertNull(fx(() -> h.stage.getScene().lookup("#code-execution-logs")));
            execution.appendRuntimeLog(ExecutionLogSeverity.INFO, "retained while hidden");
            await(() ->
                    fx(() ->
                            logMessages(gameplayTable)
                                    .equals(
                                            List.of(
                                                    "retained first message",
                                                    "different message",
                                                    "retained while hidden"))));
            assertEquals(List.of("retained first message"), fx(() -> logMessages(codeTable)));
            fire(h.stage, "code-show-logs");
            await(() ->
                    fx(() ->
                            logMessages(codeTable)
                                    .equals(
                                            List.of(
                                                    "retained first message",
                                                    "retained while hidden"))));
            closeProject(h);

            open(h, second);
            showCodeDividers(h.stage);
            await(() ->
                    fx(() ->
                            h.stage.getScene().lookup("#code-execution-log-health")
                                            instanceof Label health
                                    && !health.getText().isBlank()));
            fx(() -> {
                var scene = h.stage.getScene();
                var clean = (TableView<?>) scene.lookup("#code-execution-log-table");
                assertNotSame(codeTable, clean);
                assertTrue(logMessages(clean).isEmpty());
                assertTrue(
                        ((TextField) scene.lookup("#code-execution-log-search"))
                                .getText()
                                .isEmpty());
                return null;
            });
        }
    }

    private static void captureLogTable(
            Stage stage, String scrollId, TableView<?> table, String filename) throws Exception {
        for (int attempt = 0; attempt < 8; attempt++) {
            boolean reached =
                    fx(() -> {
                        var scene = stage.getScene();
                        scene.getRoot().applyCss();
                        scene.getRoot().layout();
                        var scroll = (ScrollPane) scene.lookup("#" + scrollId);
                        var viewport = scroll.lookup(".viewport");
                        var viewBounds = viewport.localToScene(viewport.getLayoutBounds());
                        var tableBounds = table.localToScene(table.getLayoutBounds());
                        double visibleHeight =
                                Math.min(viewBounds.getMaxY(), tableBounds.getMaxY())
                                        - Math.max(viewBounds.getMinY(), tableBounds.getMinY());
                        if (visibleHeight >= 80) {
                            writeCapture(stage, filename, scene.snapshot(null));
                            return true;
                        }
                        double excess =
                                scroll.getContent().getLayoutBounds().getHeight()
                                        - scroll.getViewportBounds().getHeight();
                        assertTrue(
                                excess > 0,
                                "The log table must fit or the scroll panel must permit scrolling");
                        double distance = tableBounds.getCenterY() - viewBounds.getCenterY();
                        double delta = distance / excess * (scroll.getVmax() - scroll.getVmin());
                        scroll.setVvalue(
                                Math.clamp(
                                        scroll.getVvalue() + delta,
                                        scroll.getVmin(),
                                        scroll.getVmax()));
                        return false;
                    });
            if (reached) {
                return;
            }
            Thread.sleep(100);
        }
        fail("At least 80px of the log table must be reachable inside " + scrollId);
    }

    private static List<String> logMessages(TableView<?> table) {
        var message =
                table.getColumns().stream()
                        .filter(column -> "Message".equals(column.getText()))
                        .findFirst()
                        .orElseThrow();
        var messages = new ArrayList<String>();
        for (int i = 0; i < table.getItems().size(); i++) {
            messages.add((String) message.getCellData(i));
        }
        return messages;
    }

    private static void assertRenderedCodeLayout(
            ProjectLocalStudioState.CodeLayout expected, Stage stage) throws Exception {
        var rendered =
                fx(() -> {
                    var scene = stage.getScene();
                    double[] positions =
                            ((SplitPane) scene.lookup("#code-split")).getDividerPositions();
                    return new ProjectLocalStudioState.CodeLayout(
                            positions[0],
                            1 - positions[1],
                            ((SplitPane) scene.lookup("#code-sidebar")).getDividerPositions()[0],
                            ((SplitPane) scene.lookup("#code-right-sidebar"))
                                    .getDividerPositions()[0],
                            ((SplitPane) scene.lookup("#code-editor-dock"))
                                    .getDividerPositions()[0],
                            ((SplitPane) scene.lookup("#code-lower-dock")).getDividerPositions()[0],
                            ((SplitPane) scene.lookup("#code-analysis-panel"))
                                    .getDividerPositions()[0],
                            ((SplitPane) scene.lookup("#code-problems-dock"))
                                    .getDividerPositions()[0]);
                });
        assertCodeLayoutNear(expected, rendered, .035);
    }

    private static void assertCodeLayoutNear(
            ProjectLocalStudioState.CodeLayout expected,
            ProjectLocalStudioState.CodeLayout actual,
            double tolerance) {
        assertAll(
                () ->
                        assertEquals(
                                expected.leftWidth(), actual.leftWidth(), tolerance, "Left width"),
                () ->
                        assertEquals(
                                expected.rightWidth(),
                                actual.rightWidth(),
                                tolerance,
                                "Right width"),
                () ->
                        assertEquals(
                                expected.leftDivider(),
                                actual.leftDivider(),
                                tolerance,
                                "Left upper/lower"),
                () ->
                        assertEquals(
                                expected.rightDivider(),
                                actual.rightDivider(),
                                tolerance,
                                "Right upper/lower"),
                () ->
                        assertEquals(
                                expected.editorDivider(),
                                actual.editorDivider(),
                                tolerance,
                                "Editor/lower"),
                () ->
                        assertEquals(
                                expected.lowerDivider(),
                                actual.lowerDivider(),
                                tolerance,
                                "Analysis/logs"),
                () ->
                        assertEquals(
                                expected.stackMemoryDivider(),
                                actual.stackMemoryDivider(),
                                tolerance,
                                "Stack/memory"),
                () ->
                        assertEquals(
                                expected.problemsDivider(),
                                actual.problemsDivider(),
                                tolerance,
                                "Problems width"));
    }

    private static void dragCodeDivider(Stage stage, String id, int index, double fraction) {
        var root = stage.getScene().getRoot();
        root.applyCss();
        root.layout();
        var split = (SplitPane) root.lookup("#" + id);
        boolean horizontal = split.getOrientation() == javafx.geometry.Orientation.HORIZONTAL;
        var divider =
                split.lookupAll(".split-pane-divider").stream()
                        .filter(node -> node.getParent() == split)
                        .sorted(
                                Comparator.comparingDouble(node ->
                                        horizontal
                                                ? node.getBoundsInParent().getCenterX()
                                                : node.getBoundsInParent().getCenterY()))
                        .skip(index)
                        .findFirst()
                        .orElseThrow();
        var start =
                divider.localToScene(
                        divider.getBoundsInLocal().getCenterX(),
                        divider.getBoundsInLocal().getCenterY());
        var end =
                split.localToScene(
                        horizontal ? split.getWidth() * fraction : split.getWidth() / 2,
                        horizontal ? split.getHeight() / 2 : split.getHeight() * fraction);
        divider.fireEvent(codeDividerEvent(MouseEvent.MOUSE_PRESSED, start, true));
        divider.fireEvent(codeDividerEvent(MouseEvent.MOUSE_DRAGGED, end, true));
        divider.fireEvent(codeDividerEvent(MouseEvent.MOUSE_RELEASED, end, false));
    }

    private static MouseEvent codeDividerEvent(
            javafx.event.EventType<MouseEvent> type,
            javafx.geometry.Point2D position,
            boolean pressed) {
        return new MouseEvent(
                type,
                position.getX(),
                position.getY(),
                position.getX(),
                position.getY(),
                MouseButton.PRIMARY,
                1,
                false,
                false,
                false,
                false,
                pressed,
                false,
                false,
                true,
                false,
                false,
                null);
    }

    private static void captureCodeNoticeLine(Stage stage, String id, boolean last, String file)
            throws Exception {
        String[] geometry = {""};
        for (int attempt = 0; attempt < 8; attempt++) {
            boolean diagnostic = attempt == 7;
            boolean reached =
                    fx(() -> {
                        var scene = stage.getScene();
                        scene.getRoot().applyCss();
                        scene.getRoot().layout();
                        var scroll = (ScrollPane) scene.lookup("#ai-tab-page");
                        var viewport = scroll.lookup(".viewport");
                        var visible = viewport.localToScene(viewport.getBoundsInLocal());
                        var label = (Label) scene.lookup("#" + id).lookup(".code-notice-detail");
                        var text = (javafx.scene.text.Text) label.lookup(".text");
                        assertNotNull(text, "The notice label must render text");
                        var bounds = text.localToScene(text.getBoundsInLocal());
                        double lineHeight = text.getFont().getSize() * 1.3;
                        double from = last ? bounds.getMaxY() - lineHeight : bounds.getMinY();
                        double to = last ? bounds.getMaxY() : bounds.getMinY() + lineHeight;
                        var workspace =
                                (javafx.scene.layout.Region) scene.lookup("#code-workspace");
                        var wrapper = (javafx.scene.layout.Region) workspace.getParent();
                        var tabs = (TabPane) scene.lookup("#project-tabs");
                        geometry[0] =
                                id
                                        + " line "
                                        + from
                                        + ".."
                                        + to
                                        + ", viewport "
                                        + visible
                                        + ", scroll "
                                        + scroll.getVvalue()
                                        + ", workspace height/min "
                                        + workspace.getHeight()
                                        + "/"
                                        + workspace.getMinHeight()
                                        + ", wrapper height/min "
                                        + wrapper.getHeight()
                                        + "/"
                                        + wrapper.minHeight(-1)
                                        + ", tabs height/min "
                                        + tabs.getHeight()
                                        + "/"
                                        + tabs.minHeight(-1);
                        if (from >= visible.getMinY() && to <= visible.getMaxY()) {
                            var image = scene.snapshot(null);
                            if (containsNoticeInk(
                                    image,
                                    bounds,
                                    from,
                                    to,
                                    (javafx.scene.paint.Color) text.getFill())) {
                                writeCapture(stage, file, image);
                                return true;
                            }
                            geometry[0] += ", no rendered text in expected line";
                        }
                        if (diagnostic) {
                            var clips = new ArrayList<String>();
                            for (Node owner = text; owner != null; owner = owner.getParent()) {
                                if (owner.getClip() != null) {
                                    var clip =
                                            owner.localToScene(owner.getClip().getBoundsInParent());
                                    clips.add(
                                            owner.getClass().getSimpleName()
                                                    + "/"
                                                    + owner.getId()
                                                    + ": "
                                                    + clip);
                                }
                            }
                            geometry[0] += ", clips=" + clips;
                            writeCapture(stage, file + "-diagnostic", scene.snapshot(null));
                        }
                        double excess = tabs.getHeight() - scroll.getViewportBounds().getHeight();
                        assertTrue(excess > 0, geometry[0]);
                        double distance = (from + to) / 2 - visible.getCenterY();
                        scroll.setVvalue(Math.clamp(scroll.getVvalue() + distance / excess, 0, 1));
                        return false;
                    });
            if (reached) {
                return;
            }
            Thread.sleep(100);
        }
        fail(
                (last ? "Last" : "First")
                        + " line must be rendered inside the scroll viewport. "
                        + geometry[0]);
    }

    private static boolean containsNoticeInk(
            javafx.scene.image.WritableImage image,
            javafx.geometry.Bounds text,
            double from,
            double to,
            javafx.scene.paint.Color expected) {
        var pixels = image.getPixelReader();
        int matches = 0;
        for (int y = Math.max(0, (int) Math.ceil(from)); y < Math.min(to, image.getHeight()); y++) {
            for (int x = Math.max(0, (int) Math.ceil(text.getMinX()));
                    x < Math.min(text.getMaxX(), image.getWidth());
                    x++) {
                var pixel = pixels.getColor(x, y);
                if (Math.abs(pixel.getRed() - expected.getRed()) < .025
                        && Math.abs(pixel.getGreen() - expected.getGreen()) < .025
                        && Math.abs(pixel.getBlue() - expected.getBlue()) < .025
                        && ++matches >= 12) {
                    return true;
                }
            }
        }
        return false;
    }
}
