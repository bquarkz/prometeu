package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopRobotSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;
import static p.studio.app.StudioSourcePumpSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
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
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.project.*;
import p.studio.core.session.LspLifecyclePort;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.window.*;

/** Project chrome, AI and play desktop scenarios. */
@Tag("integration")
final class StudioProjectChromeDesktopTest extends StudioDesktopWindowSupport {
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
    void codePreviewShowsItsPresentationStates() throws Exception {
        fx(() -> {
            var stage = new Stage();
            try (var appearance =
                    new AppearanceContext(
                            PresentationSettings.defaults(Locale.ENGLISH),
                            p.studio.ui.javafx.i18n.Messages.load(System.err::println),
                            FontResources.load(System.err::println),
                            value -> {})) {
                var preview = new p.studio.ui.javafx.code.CodeWorkspacePreview(appearance);
                appearance.attach(preview);
                stage.setScene(new javafx.scene.Scene(preview, 680, 480));
                stage.show();
                preview.applyCss();
                preview.layout();
                var states = (ComboBox<?>) preview.lookup("#code-preview-state");
                var documents = preview.lookup("#code-documents-notice");
                var toolbar = preview.lookup("#code-command-bar");
                String[] expected = {
                    "No documents open",
                    "Opening document",
                    "Document could not be opened",
                    "No documents open"
                };
                for (int i = 0; i < expected.length; i++) {
                    states.getSelectionModel().select(i);
                    assertSame(documents, preview.lookup("#code-documents-notice"));
                    assertSame(toolbar, preview.lookup("#code-command-bar"));
                    assertCentralToolbar(stage.getScene(), false);
                    assertTrue(
                            documents.lookupAll(".label").stream()
                                    .filter(Label.class::isInstance)
                                    .map(Label.class::cast)
                                    .anyMatch(label ->
                                            label.getText()
                                                    .equals(
                                                            expected[
                                                                    states.getSelectionModel()
                                                                            .getSelectedIndex()])));
                    assertEquals(i == 1, documents.lookup(".progress-indicator").isVisible());
                }
            } finally {
                stage.hide();
            }
            return null;
        });
    }

    @Test
    void projectChromeKeepsEqualStripsAndContextualFooterAcrossThemesAndScales() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "A long project name to exercise ellipsis",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        known.remember(project);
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
            open(h, project);
            for (Theme theme : Theme.values())
                for (StudioLanguage language : StudioLanguage.values())
                    for (double scale : new double[] {1, 2}) {
                        fx(() -> {
                            h.window.openPreferences();
                            return null;
                        });
                        Stage preferences = settings();
                        fx(() -> {
                            ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select"))
                                    .setValue(theme);
                            ((ComboBox<StudioLanguage>)
                                            preferences.getScene().lookup("#language-select"))
                                    .setValue(language);
                            selectLayoutFixtureScale(preferences, scale);
                            return null;
                        });
                        fire(preferences, "settings-apply");
                        await(() -> fx(() -> !preferences.isShowing()));
                        for (double width : new double[] {1200, 680}) {
                            fx(() -> {
                                h.stage.setWidth(width);
                                h.stage.setHeight(width == 680 ? 480 : 850);
                                return null;
                            });
                            capture(
                                    h.stage,
                                    "chrome-" + theme + "-" + language + "-" + scale + "-" + width);
                            fx(() -> {
                                var scene = h.stage.getScene();
                                var header =
                                        (javafx.scene.layout.Region) scene.lookup("#studio-header");
                                var footer =
                                        (javafx.scene.layout.Region)
                                                scene.lookup("#studio-footer-bar");
                                assertEquals(header.getHeight(), footer.getHeight(), .1);
                                assertEquals(
                                        scene.getHeight(),
                                        footer.localToScene(0, footer.getHeight()).getY(),
                                        1);
                                var play =
                                        scene.lookup("#play")
                                                .localToScene(
                                                        scene.lookup("#play").getBoundsInLocal());
                                var pause =
                                        scene.lookup("#pause")
                                                .localToScene(
                                                        scene.lookup("#pause").getBoundsInLocal());
                                assertEquals(scene.getWidth() - 12, pause.getMaxX(), 1);
                                var navigation =
                                        scene.lookup("#studio-menus")
                                                .localToScene(
                                                        scene.lookup("#studio-menus")
                                                                .getBoundsInLocal());
                                assertTrue(
                                        navigation.getMaxY() <= play.getMinY()
                                                || navigation.getMaxX() + 12 <= play.getMinX(),
                                        "Menus and execution must not overlap");
                                assertTrue(
                                        play.getMinX() >= 0 && pause.getMaxX() <= scene.getWidth());
                                assertTrue(header.localToScene(0, 0).getY() >= play.getMaxY());
                                var workspace =
                                        (javafx.scene.layout.Region)
                                                scene.lookup("#empty-workspace");
                                var workspaceBounds =
                                        workspace.localToScene(workspace.getBoundsInLocal());
                                double above =
                                        workspaceBounds.getMinY()
                                                - header.localToScene(0, header.getHeight()).getY();
                                double below =
                                        footer.localToScene(0, 0).getY()
                                                - workspaceBounds.getMaxY();
                                assertTrue(
                                        above > 0 && below > 0,
                                        "Workspace needs breathing room above and below");
                                assertEquals(
                                        above,
                                        below,
                                        1,
                                        "Workspace must have balanced vertical spacing");
                                assertNull(
                                        workspace.getShape(),
                                        "Workspace must not have the outer decorative silhouette");
                                assertTrue(
                                        workspace.getBorder() == null
                                                || workspace.getBorder().getStrokes().isEmpty(),
                                        "Workspace must not draw an outer border");
                                assertTrue(
                                        workspace.getBackground() == null
                                                || workspace.getBackground().getFills().size() <= 1,
                                        "Workspace must not retain the layered panel bevel");
                                var menu =
                                        ((MenuBar) scene.lookup("#studio-menus"))
                                                .getMenus()
                                                .getFirst();
                                assertEquals("Prometeu Studio", menu.getText());
                                assertNotNull(menu.getGraphic());
                                var tabs = (TabPane) scene.lookup("#project-tabs");
                                assertTrue(tabs.getStyleClass().contains("studio-tabs"));
                                assertUniformTabs(tabs);
                                assertTrue(
                                        tabs.lookupAll(".tab").stream()
                                                .filter(n ->
                                                        n instanceof javafx.scene.layout.Region)
                                                .allMatch(n ->
                                                        ((javafx.scene.layout.Region) n).getShape()
                                                                != null));
                                var split = (SplitPane) scene.lookup("#gameplay-split");
                                assertSame(split, tabs.getTabs().getFirst().getContent());
                                assertEquals(
                                        javafx.geometry.Orientation.VERTICAL,
                                        split.getOrientation());
                                assertNotNull(split.lookup("#execution-logs"));
                                assertNotNull(split.lookup("#play-viewport"));
                                var outline = scene.lookup("#tab-content-outline");
                                assertTrue(outline.isVisible());
                                assertTrue(outline.isMouseTransparent());
                                assertFalse(outline.isManaged());
                                var frame = outline.localToScene(outline.getBoundsInLocal());
                                var contents = split.localToScene(split.getLayoutBounds());
                                assertTrue(
                                        frame.getMinX() <= contents.getMinX()
                                                && frame.getMaxX() >= contents.getMaxX(),
                                        "Frame must span the content width");
                                assertTrue(
                                        frame.getMinY() <= contents.getMinY()
                                                && frame.getMaxY() >= contents.getMaxY(),
                                        "Frame must enclose game and logs");
                                return null;
                            });
                            if ((width == 1200
                                            && scale == 1
                                            && language == StudioLanguage.ENGLISH
                                            && theme == Theme.DARK)
                                    || (language == StudioLanguage.PORTUGUESE
                                            && theme == Theme.LIGHT
                                            && (width == 1200 && scale == 1
                                                    || width == 680 && scale == 2))) {
                                verifyArenasTab(h.stage, language, width == 680);
                            }
                        }
                    }
            var unknown =
                    fx(() -> {
                        var tabs = (TabPane) h.stage.getScene().lookup("#project-tabs");
                        var footer =
                                (p.studio.ui.javafx.shell.TabStatusFooter)
                                        h.stage.getScene().lookup("#studio-footer");
                        var empty = new Tab("Fixture view");
                        tabs.getTabs().add(empty);
                        tabs.getSelectionModel().select(empty);
                        assertEquals("", footer.getText());
                        var information =
                                new javafx.beans.property.SimpleStringProperty("Fixture status");
                        footer.information(empty, information);
                        assertEquals("Fixture status", footer.getText());
                        information.set("Updated status");
                        assertEquals("Updated status", footer.getText());
                        return empty;
                    });
            capture(h.stage, "empty-tab");
            fx(() -> {
                assertFalse(
                        h.stage.getScene().lookup("#tab-content-outline").isVisible(),
                        "Empty tab must not keep the previous outline");
                ((TabPane) h.stage.getScene().lookup("#project-tabs")).getTabs().remove(unknown);
                ((TabPane) h.stage.getScene().lookup("#project-tabs"))
                        .getSelectionModel()
                        .selectFirst();
                assertTrue(
                        ((Label) h.stage.getScene().lookup("#studio-footer"))
                                .getText()
                                .startsWith("Gameplay"));
                return null;
            });
            capture(h.stage, "restored-gameplay-tab");
            assertTrue(fx(() -> h.stage.getScene().lookup("#tab-content-outline").isVisible()));
            var execution = fx(() -> h.window.projectSession().executionSession());
            fx(() -> {
                execution.beginPreparationCycle();
                execution.transitionToConnecting();
                execution.transitionToRunning();
                return null;
            });
            await(() ->
                    fx(() ->
                            ((ToggleButton) h.stage.getScene().lookup("#pause"))
                                    .getText()
                                    .equals("Pause")));
            var before =
                    fx(() ->
                            h.stage
                                    .getScene()
                                    .lookup("#pause")
                                    .localToScene(
                                            h.stage
                                                    .getScene()
                                                    .lookup("#pause")
                                                    .getBoundsInLocal()));
            fx(() -> {
                execution.transitionToPausing();
                execution.transitionToPaused();
                return null;
            });
            await(() ->
                    fx(() ->
                            ((ToggleButton) h.stage.getScene().lookup("#pause"))
                                    .getText()
                                    .equals("Resume")));
            var after =
                    fx(() ->
                            h.stage
                                    .getScene()
                                    .lookup("#pause")
                                    .localToScene(
                                            h.stage
                                                    .getScene()
                                                    .lookup("#pause")
                                                    .getBoundsInLocal()));
            assertEquals(before.getMinX(), after.getMinX(), .1);
            assertEquals(before.getWidth(), after.getWidth(), .1);
            fx(() -> {
                execution.transitionToResuming();
                execution.transitionToRunning();
                execution.transitionToStopping();
                execution.transitionToStopped();
                return null;
            });
        }
    }

    private static void verifyArenasTab(Stage stage, StudioLanguage language, boolean minimumSize)
            throws Exception {
        var tabs = fx(() -> (TabPane) stage.getScene().lookup("#project-tabs"));
        var arenas =
                fx(() ->
                        tabs.getTabs().stream()
                                .filter(t -> "arenas-tab".equals(t.getId()))
                                .findFirst()
                                .orElseThrow());
        var scroll = fx(() -> (ScrollPane) stage.getScene().lookup("#ai-tab-page"));
        fx(() -> {
            tabs.getSelectionModel().select(arenas);
            if (minimumSize) {
                stage.getScene().getRoot().applyCss();
                stage.getScene().getRoot().layout();
                var heading = arenas.getContent().lookup(".studio-arenas-panel-title");
                var viewport = scroll.lookup(".viewport");
                double bottom = viewport.localToScene(viewport.getLayoutBounds()).getMaxY();
                double overflow =
                        scroll.getContent().getLayoutBounds().getHeight()
                                - scroll.getViewportBounds().getHeight();
                double clipped = heading.localToScene(heading.getLayoutBounds()).getMaxY() - bottom;
                if (clipped > 0 && overflow > 0)
                    scroll.setVvalue(Math.min(1, scroll.getVvalue() + (clipped + 8) / overflow));
            }
            return null;
        });
        capture(stage, "arenas-" + language + (minimumSize ? "-minimum" : ""));
        fx(() -> {
            assertEquals("Arenas", arenas.getText());
            var layout = (SplitPane) arenas.getContent();
            assertEquals(2, layout.getDividers().size());
            var area = (javafx.scene.layout.Region) layout.getItems().getFirst();
            assertTrue(area.getChildrenUnmodifiable().isEmpty());
            assertTrue(area.getWidth() > 0 && area.getHeight() > 0);
            double right = area.localToScene(area.getLayoutBounds()).getMaxX();
            var headings =
                    language == StudioLanguage.ENGLISH
                            ? List.of("Hierarchy", "Inspector")
                            : List.of("Hierarquia", "Inspetor");
            for (int i = 0; i < headings.size(); i++) {
                var panel = (javafx.scene.layout.VBox) layout.getItems().get(i + 1);
                assertEquals(2, panel.getChildren().size());
                var heading = (Label) panel.lookup(".studio-arenas-panel-title");
                assertEquals(headings.get(i), heading.getText());
                assertTrue(heading.getWidth() >= heading.prefWidth(-1) - 1);
                var visible = scroll.lookup(".viewport");
                assertTrue(
                        visible.localToScene(visible.getLayoutBounds())
                                .contains(heading.localToScene(heading.getLayoutBounds())),
                        () ->
                                "Title "
                                        + heading.localToScene(heading.getLayoutBounds())
                                        + " outside viewport "
                                        + visible.localToScene(visible.getLayoutBounds())
                                        + " scroll "
                                        + scroll.getVvalue()
                                        + " max "
                                        + scroll.getVmax()
                                        + " content "
                                        + scroll.getContent().getLayoutBounds());
                var bounds = panel.localToScene(panel.getLayoutBounds());
                assertTrue(
                        bounds.getMinX() >= right + 5, "Each panel has its own draggable divider");
                assertEquals(area.getHeight(), bounds.getHeight(), 1);
                right = bounds.getMaxX();
            }
            assertTrue(right <= stage.getScene().getWidth());
            assertEquals("", ((Label) stage.getScene().lookup("#studio-footer")).getText());
            tabs.getSelectionModel().selectFirst();
            scroll.setVvalue(0);
            return null;
        });
    }

    @Test
    void aiVisualSharesOnePromptAndDiscardsItOnProjectClose() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "AI presentation",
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
            open(h, project);
            await(() -> fx(h.stage::isShowing));
            var tabs = fx(() -> (TabPane) h.stage.getScene().lookup("#project-tabs"));
            var ai =
                    fx(() ->
                            tabs.getTabs().stream()
                                    .filter(t -> "ai-tab".equals(t.getId()))
                                    .findFirst()
                                    .orElseThrow());
            var surface = fx(() -> h.stage.getScene().lookup("#game-surface"));
            foreground(h.stage);
            fx(() -> {
                surface.requestFocus();
                return null;
            });
            var access = fx(() -> (ToggleButton) h.stage.getScene().lookup("#ai-prompt-toggle"));
            assertFalse(fx(access::isSelected));
            var inactiveBackground = fx(() -> access.getBackground());
            fire(h.stage, "ai-prompt-toggle");
            var prompt = fx(() -> (TextArea) h.stage.getScene().lookup("#ai-prompt"));
            assertNotNull(prompt);
            assertTrue(fx(prompt::isDisabled));
            fire(h.stage, "ai-compact-new-chat");
            capture(h.stage, "ai-drawer-initial-focus");
            assertTrue(fx(access::isSelected));
            assertNotEquals(
                    inactiveBackground,
                    fx(access::getBackground),
                    "An open prompt needs a distinct footer control background");
            assertNull(fx(() -> h.stage.getScene().lookup("#ai-prompt-collapse")));
            assertSame(
                    prompt,
                    fx(() -> h.stage.getScene().getFocusOwner()),
                    "Opening the drawer must move keyboard focus to the prompt");
            await(() -> fx(prompt::isFocused));
            assertFalse(fx(surface::isFocused));
            fx(() -> {
                prompt.setText("Draft across views · personagem");
                return null;
            });
            capture(h.stage, "ai-drawer-dark-en");
            fx(() -> {
                var scene = h.stage.getScene();
                var host = (SplitPane) scene.lookup("#ai-workspace-host");
                var drawer = (ScrollPane) scene.lookup("#ai-prompt-drawer");
                var upper = host.getItems().getFirst();
                assertTrue(
                        upper.localToScene(upper.getBoundsInLocal()).getMaxY()
                                <= drawer.localToScene(0, 0).getY());
                var footer = scene.lookup("#studio-footer-bar");
                assertTrue(
                        drawer.localToScene(drawer.getBoundsInLocal()).getMaxY()
                                <= footer.localToScene(0, 0).getY());
                host.setDividerPositions(.45);
                return null;
            });
            capture(h.stage, "ai-drawer-resized");
            fire(h.stage, "ai-prompt-toggle");
            await(() -> fx(surface::isFocused));
            assertFalse(fx(access::isSelected));
            assertNull(fx(() -> h.stage.getScene().lookup("#ai-prompt")));
            fire(h.stage, "ai-prompt-toggle");
            assertSame(prompt, fx(() -> h.stage.getScene().lookup("#ai-prompt")));
            assertEquals("Draft across views · personagem", fx(prompt::getText));

            fx(() -> {
                tabs.getSelectionModel().select(ai);
                return null;
            });
            capture(h.stage, "ai-workspace-dark-en");
            fx(() -> {
                var scene = h.stage.getScene();
                assertSame(prompt, scene.lookup("#ai-prompt"));
                assertEquals(1, scene.getRoot().lookupAll("#ai-prompt").size());
                assertNull(scene.lookup("#ai-prompt-drawer"));
                assertTrue(((SplitPane) scene.lookup("#ai-workspace-host")).getItems().size() == 1);
                for (String id : List.of("ai-load-chat", "ai-attach", "ai-send"))
                    assertTrue(scene.lookup("#" + id).isDisabled(), id);
                assertEquals(1, ((ListView<?>) scene.lookup("#ai-chats")).getItems().size());
                return null;
            });
            fire(h.stage, "ai-prompt-toggle");
            await(() -> fx(prompt::isFocused));
            assertTrue(
                    fx(access::isSelected),
                    "The inline composer remains visible when its footer icon is clicked");
            assertEquals("Draft across views · personagem", fx(prompt::getText));
            fx(() -> {
                tabs.getSelectionModel().selectFirst();
                return null;
            });
            assertSame(prompt, fx(() -> h.stage.getScene().lookup("#ai-prompt")));

            // Theme/language/scale changes preserve the one draft and keep constrained layouts
            // scrollable.
            for (Theme theme : Theme.values())
                for (StudioLanguage language : StudioLanguage.values()) {
                    fx(() -> {
                        h.window.openPreferences();
                        return null;
                    });
                    var preferences = settings();
                    fx(() -> {
                        ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select"))
                                .setValue(theme);
                        ((ComboBox<StudioLanguage>)
                                        preferences.getScene().lookup("#language-select"))
                                .setValue(language);
                        selectLayoutFixtureScale(preferences, 2.0);
                        return null;
                    });
                    fire(preferences, "settings-apply");
                    await(() -> fx(() -> !preferences.isShowing()));
                    fx(() -> {
                        h.stage.setWidth(680);
                        h.stage.setHeight(480);
                        return null;
                    });
                    capture(h.stage, "ai-drawer-min-200-" + theme + "-" + language);
                    fx(() -> {
                        var scene = h.stage.getScene();
                        var drawer = (ScrollPane) scene.lookup("#ai-prompt-drawer");
                        var host = (SplitPane) scene.lookup("#ai-workspace-host");
                        assertTrue(drawer.getHeight() >= 90);
                        assertTrue(
                                ((javafx.scene.layout.Region) host.getItems().getFirst())
                                                .getHeight()
                                        >= 80);
                        assertEquals(1, scene.getRoot().lookupAll("#ai-prompt").size());
                        assertEquals("Draft across views · personagem", prompt.getText());
                        assertEquals(
                                language == StudioLanguage.PORTUGUESE ? "IA" : "AI", ai.getText());
                        assertUniformTabs(tabs);
                        ((ScrollPane) scene.lookup("#project-workspace-scroll")).setVvalue(1);
                        drawer.setVvalue(1);
                        return null;
                    });
                    capture(h.stage, "ai-drawer-min-200-bottom-" + theme + "-" + language);
                    fx(() -> {
                        var scene = h.stage.getScene();
                        var drawer = (ScrollPane) scene.lookup("#ai-prompt-drawer");
                        var visible = drawer.lookup(".viewport");
                        var viewport = visible.localToScene(visible.getBoundsInLocal());
                        var send = scene.lookup("#ai-send");
                        var command = send.localToScene(send.getBoundsInLocal());
                        assertTrue(
                                command.getMaxY() <= viewport.getMaxY() + 1,
                                "Scrolling must reveal the bottom prompt controls");
                        tabs.getSelectionModel().select(ai);
                        return null;
                    });
                    capture(h.stage, "ai-workspace-min-200-" + theme + "-" + language);
                    fx(() -> {
                        tabs.getSelectionModel().selectFirst();
                        return null;
                    });
                }
            fx(() -> {
                h.stage.setWidth(1200);
                h.stage.setHeight(850);
                h.window.openPreferences();
                return null;
            });
            var finalPreferences = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) finalPreferences.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.PORTUGUESE);
                ((ComboBox<Double>) finalPreferences.getScene().lookup("#scale-select"))
                        .setValue(1.);
                return null;
            });
            fire(finalPreferences, "settings-apply");
            await(() -> fx(() -> !finalPreferences.isShowing()));
            fx(() -> {
                tabs.getSelectionModel().select(ai);
                return null;
            });
            capture(h.stage, "ai-workspace-light-pt");
            fx(() -> {
                h.window.openPreferences();
                return null;
            });
            var configuration = settings();
            capture(configuration, "ai-settings-chatgpt-only");
            fx(() -> {
                var scene = configuration.getScene();
                assertEquals("Codex", ((Label) scene.lookup("#ai-agent")).getText());
                assertEquals(
                        "Login ChatGPT", ((Label) scene.lookup("#ai-authentication")).getText());
                assertTrue(scene.lookup("#ai-login").isDisabled());
                assertNull(scene.lookup("#ai-api-key"));
                return null;
            });
            fire(configuration, "settings-cancel");
            closeProject(h);
            assertEquals(
                    "", fx(prompt::getText), "Closing a project must discard its transient prompt");
            open(h, project);
            await(() -> fx(h.stage::isShowing));
            fire(h.stage, "ai-prompt-toggle");
            assertNotSame(prompt, fx(() -> h.stage.getScene().lookup("#ai-prompt")));
            assertEquals(
                    "", fx(() -> ((TextArea) h.stage.getScene().lookup("#ai-prompt")).getText()));
        }
    }

    @Test
    void playConfirmsAndSavesAllEditedDocumentsBeforeStarting() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows =
                new p.studio.core.project.preferences.JsonWindowStateStore(
                        temporary.resolve("windows.json"), mapper);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Play saves",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var first = project.rootPath().resolve("src/first.pbs");
        var second = project.rootPath().resolve("src/second.pbs");
        Files.writeString(first, "fn first() {}\n");
        Files.writeString(second, "fn second() {}\n");
        RuntimeSettingsStore runtimes =
                new RuntimeSettingsStore() {
                    public String load() {
                        return "/fixture/runtime";
                    }

                    public void save(String path) {}
                };
        var starts = new AtomicInteger();
        var observed = new AtomicReference<List<String>>();
        ExecutionControllerFactory executions =
                (ref, setup, session) ->
                        new ExecutionController() {
                            @SuppressWarnings("unchecked")
                            public p.studio.api.operation.OperationHandle<ExecutionSnapshot>
                                    play() {
                                try {
                                    observed.set(
                                            List.of(
                                                    Files.readString(first),
                                                    Files.readString(second)));
                                } catch (java.io.IOException e) {
                                    throw new java.io.UncheckedIOException(e);
                                }
                                starts.incrementAndGet();
                                return (p.studio.api.operation.OperationHandle<ExecutionSnapshot>)
                                        Proxy.newProxyInstance(
                                                getClass().getClassLoader(),
                                                new Class[] {
                                                    p.studio.api.operation.OperationHandle.class
                                                },
                                                (proxy, method, args) -> {
                                                    if (method.getName().equals("completion"))
                                                        return CompletableFuture.completedFuture(
                                                                session.snapshot());
                                                    throw new AssertionError(method.getName());
                                                });
                            }

                            public void stop() {}

                            public void close() {}
                        };
        var lsp =
                new LspLifecyclePort() {
                    public void boot(ProjectReference ref) {}

                    public void shutdown(ProjectReference ref) {}
                };
        try (var operations = Executors.newSingleThreadExecutor();
                var sessions =
                        new StudioApplicationConfiguration()
                                .projectSessionFactory(
                                        new ProjectLocalStudioStateStore(mapper),
                                        setups,
                                        lsp,
                                        new ProjectAccessRegistry(),
                                        new ExecutorOperationExecutor(operations),
                                        p.studio.api.automation.AutomationConnectionLifecycle
                                                .none(),
                                        p.studio.api.automation.AgentIntegrationPreparation
                                                .unavailable(),
                                        null,
                                        null,
                                        null);
                var h = launch(catalog, known, setups, windows, runtimes, executions, sessions)) {
            openCode(h, project);
            var files = showFilesForOpening(h);
            var one = openAuthoringDocument(h.stage, files, "first.pbs");
            fx(() -> {
                replaceEditorText(one, 0, 0, "// edited first\n");
                return null;
            });
            var two = openAuthoringDocument(h.stage, files, "second.pbs");
            fx(() -> {
                replaceEditorText(two, 0, 0, "// edited second\n");
                return null;
            });
            fire(h.stage, "play");
            var dialog = chatDialog("code-document-play-dialog");
            assertEquals(0, starts.get());
            fire(dialog, "code-document-play-cancel");
            await(() -> fx(() -> !dialog.isShowing()));
            assertEquals("fn first() {}\n", Files.readString(first));
            assertEquals(0, starts.get());
            fire(h.stage, "play");
            var saveDialog = chatDialog("code-document-play-dialog");
            fire(saveDialog, "code-document-play-save");
            await(() -> starts.get() == 1);
            assertEquals(
                    List.of(
                            "// edited first\nfn first() {}\n",
                            "// edited second\nfn second() {}\n"),
                    observed.get());
        }
    }

    @Test
    void startingPlayCollapsesThePromptWithoutDiscardingTheText() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Play navigation",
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
                        return "/fixture/runtime";
                    }

                    public void save(String path) {}
                };
        var starts = new AtomicInteger();
        ExecutionControllerFactory executions =
                (ref, setup, session) ->
                        new ExecutionController() {
                            @SuppressWarnings("unchecked")
                            public p.studio.api.operation.OperationHandle<ExecutionSnapshot>
                                    play() {
                                starts.incrementAndGet();
                                return (p.studio.api.operation.OperationHandle<ExecutionSnapshot>)
                                        Proxy.newProxyInstance(
                                                getClass().getClassLoader(),
                                                new Class[] {
                                                    p.studio.api.operation.OperationHandle.class
                                                },
                                                (proxy, method, args) -> {
                                                    if (method.getName().equals("completion"))
                                                        return CompletableFuture.completedFuture(
                                                                session.snapshot());
                                                    throw new AssertionError(method.getName());
                                                });
                            }

                            public void stop() {}

                            public void close() {}
                        };
        try (var h = harness(catalog, known, setups, windows, runtimes, executions)) {
            open(h, project);
            await(() -> fx(h.stage::isShowing));
            StudioDesktopRobotSupport.focus(h.stage);
            var tabs = fx(() -> (TabPane) h.stage.getScene().lookup("#project-tabs"));
            fire(h.stage, "ai-prompt-toggle");
            fire(h.stage, "ai-compact-new-chat");
            var prompt = fx(() -> (TextArea) h.stage.getScene().lookup("#ai-prompt"));
            fx(() -> {
                prompt.setText("Keep this draft while playing");
                tabs.getSelectionModel().selectLast();
                return null;
            });
            // Exercise starting from the AI tab, and then from Gameplay with an open drawer.
            for (int expected = 1; expected <= 2; expected++) {
                fire(h.stage, "play");
                int count = expected;
                await(() -> starts.get() == count);
                await(() ->
                        fx(() ->
                                "game-surface".equals(h.stage.getScene().getFocusOwner().getId())));
                fx(() -> {
                    assertEquals(
                            "gameplay-tab", tabs.getSelectionModel().getSelectedItem().getId());
                    assertNull(h.stage.getScene().lookup("#ai-prompt-drawer"));
                    assertFalse(
                            ((ToggleButton) h.stage.getScene().lookup("#ai-prompt-toggle"))
                                    .isSelected());
                    assertEquals("Keep this draft while playing", prompt.getText());
                    return null;
                });
                fire(h.stage, "ai-prompt-toggle");
                assertSame(prompt, fx(() -> h.stage.getScene().lookup("#ai-prompt")));
            }
            capture(h.stage, "ai-footer-active-uniform-tabs");
        }
    }

    private static void assertUniformTabs(TabPane tabs) {
        var headers =
                tabs.lookupAll(".tab").stream()
                        .filter(javafx.scene.layout.Region.class::isInstance)
                        .map(javafx.scene.layout.Region.class::cast)
                        .toList();
        assertTrue(headers.size() >= 2);
        double width = headers.getFirst().getWidth();
        for (var header : headers)
            assertEquals(width, header.getWidth(), 1, "All tab headers must have equal width");
    }

    @Test
    @SuppressWarnings("unchecked")
    void localChatsSynchronizeDraftsDialogsAndProjectLifetime() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Local chats",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                4,
                                null));
        var other =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Another project",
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
            open(h, project);
            await(() -> fx(h.stage::isShowing));
            StudioDesktopRobotSupport.focus(h.stage);
            var tabs = fx(() -> (TabPane) h.stage.getScene().lookup("#project-tabs"));
            fire(h.stage, "ai-prompt-toggle");
            var prompt = fx(() -> (TextArea) h.stage.getScene().lookup("#ai-prompt"));
            var selector =
                    fx(() -> (ComboBox<Object>) h.stage.getScene().lookup("#ai-chat-select"));
            assertTrue(fx(prompt::isDisabled));
            assertTrue(fx(selector::isDisabled));
            fire(h.stage, "ai-compact-new-chat");
            var a = fx(selector::getValue);
            assertNotNull(a);
            assertEquals(
                    "gameplay-tab", fx(() -> tabs.getSelectionModel().getSelectedItem().getId()));
            String draftA = "A\ntexto com espaços  ", draftB = "B · personagem";
            fx(() -> {
                prompt.setText(draftA);
                tabs.getSelectionModel().selectLast();
                return null;
            });
            var list = fx(() -> (ListView<Object>) h.stage.getScene().lookup("#ai-chats"));
            fire(h.stage, "ai-new-chat");
            var b = fx(selector::getValue);
            assertNotEquals(a, b);
            fx(() -> {
                assertEquals("", prompt.getText());
                prompt.setText(draftB);
                list.getSelectionModel().select(a);
                return null;
            });
            assertEquals(draftA, fx(prompt::getText));
            assertEquals(a, fx(selector::getValue));
            fx(() -> {
                tabs.getSelectionModel().selectFirst();
                selector.setValue(b);
                return null;
            });
            assertEquals(draftB, fx(prompt::getText));
            assertEquals(b, fx(() -> list.getSelectionModel().getSelectedItem()));
            fx(() -> {
                list.getSelectionModel().clearSelection();
                selector.setValue(null);
                return null;
            });
            await(() ->
                    fx(() ->
                            b.equals(selector.getValue())
                                    && b.equals(list.getSelectionModel().getSelectedItem())));
            assertEquals(draftB, fx(prompt::getText));

            chatAction(h.stage, "ai-compact-rename-chat");
            Stage rename = chatDialog("ai-rename-dialog");
            fx(() -> {
                ((TextField) rename.getScene().lookup("#ai-rename-title")).setText(" \n ");
                return null;
            });
            fire(rename, "ai-dialog-confirm");
            assertTrue(fx(rename::isShowing));
            assertTrue(fx(() -> rename.getScene().lookup("#ai-rename-error").isVisible()));
            assertEquals(b, fx(selector::getValue));
            assertEquals(draftB, fx(prompt::getText));
            fx(() -> {
                ((TextField) rename.getScene().lookup("#ai-rename-title"))
                        .setText("  Sprite work  ");
                return null;
            });
            fire(rename, "ai-dialog-confirm");
            await(() -> fx(() -> !rename.isShowing()));
            var renamedB = fx(selector::getValue);
            fx(() -> {
                assertEquals("Sprite work", ((Labeled) selector.getButtonCell()).getText());
                assertEquals(renamedB, list.getSelectionModel().getSelectedItem());
                assertTrue(
                        ((Label) h.stage.getScene().lookup("#ai-chat-title"))
                                .getText()
                                .contains("Sprite work"));
                assertEquals(draftB, prompt.getText());
                tabs.getSelectionModel().selectLast();
                return null;
            });
            fire(h.stage, "ai-rename-chat");
            Stage cancelledRename = chatDialog("ai-rename-dialog");
            fx(() -> {
                ((TextField) cancelledRename.getScene().lookup("#ai-rename-title"))
                        .setText("Do not apply");
                return null;
            });
            fire(cancelledRename, "ai-dialog-cancel");
            assertEquals(renamedB, fx(selector::getValue));
            fx(() -> {
                tabs.getSelectionModel().selectFirst();
                return null;
            });
            chatAction(h.stage, "ai-compact-delete-chat");
            Stage cancelledDelete = chatDialog("ai-delete-dialog");
            assertTrue(
                    fx(() ->
                            ((DialogPane) cancelledDelete.getScene().lookup("#ai-delete-dialog"))
                                    .getContentText()
                                    .contains("Sprite work")));
            fire(cancelledDelete, "ai-dialog-cancel");
            assertEquals(2, fx(() -> list.getItems().size()));
            assertEquals(draftB, fx(prompt::getText));
            capture(h.stage, "ai-local-chats-footer");

            fx(() -> {
                tabs.getSelectionModel().selectLast();
                return null;
            });
            fire(h.stage, "ai-delete-chat");
            fire(chatDialog("ai-delete-dialog"), "ai-dialog-confirm");
            assertEquals(a, fx(selector::getValue));
            assertEquals(draftA, fx(prompt::getText));
            fire(h.stage, "ai-new-chat");
            var c = fx(selector::getValue);
            fx(() -> {
                prompt.setText("C");
                list.getSelectionModel().select(a);
                return null;
            });
            fire(h.stage, "ai-delete-chat");
            fire(chatDialog("ai-delete-dialog"), "ai-dialog-confirm");
            assertEquals(c, fx(selector::getValue));
            assertEquals("C", fx(prompt::getText));
            fire(h.stage, "ai-delete-chat");
            fire(chatDialog("ai-delete-dialog"), "ai-dialog-confirm");
            assertTrue(fx(() -> list.getItems().isEmpty()));
            assertNull(fx(selector::getValue));
            assertTrue(fx(prompt::isDisabled));
            assertTrue(fx(() -> h.stage.getScene().lookup("#ai-rename-chat").isDisabled()));
            assertTrue(fx(() -> h.stage.getScene().lookup("#ai-delete-chat").isDisabled()));
            fire(h.stage, "ai-new-chat");
            fx(() -> {
                prompt.setText("Discard on close");
                h.window.openPreferences();
                return null;
            });
            Stage preferences = settings();
            fx(() -> {
                ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select"))
                        .setValue(Theme.LIGHT);
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.PORTUGUESE);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> !preferences.isShowing()));
            assertEquals("Discard on close", fx(prompt::getText));
            fire(h.stage, "ai-rename-chat");
            Stage portugueseRename = chatDialog("ai-rename-dialog");
            assertEquals("Renomear chat", fx(portugueseRename::getTitle));
            fx(() -> {
                ((TextField) portugueseRename.getScene().lookup("#ai-rename-title"))
                        .setText("Trabalho local");
                return null;
            });
            fire(portugueseRename, "ai-dialog-confirm");
            capture(h.stage, "ai-local-chats-light-pt");
            fire(h.stage, "ai-rename-chat");
            Stage pending = chatDialog("ai-rename-dialog");
            // Closing with a dialog open must discard it without applying its edited title.
            closeProject(h);
            assertFalse(fx(pending::isShowing));
            assertEquals("", fx(prompt::getText));
            assertTrue(fx(() -> list.getItems().isEmpty()));
            open(h, project);
            await(() -> fx(h.stage::isShowing));
            fire(h.stage, "ai-prompt-toggle");
            var reopenedSelector =
                    fx(() -> (ComboBox<?>) h.stage.getScene().lookup("#ai-chat-select"));
            assertTrue(fx(() -> reopenedSelector.getItems().isEmpty()));
            fire(h.stage, "ai-compact-new-chat");
            fx(() -> {
                ((TextArea) h.stage.getScene().lookup("#ai-prompt")).setText("First project only");
                return null;
            });
            closeProject(h);
            open(h, other);
            await(() -> fx(h.stage::isShowing));
            fire(h.stage, "ai-prompt-toggle");
            assertTrue(
                    fx(() ->
                            ((ComboBox<?>) h.stage.getScene().lookup("#ai-chat-select"))
                                    .getItems()
                                    .isEmpty()));
            assertEquals(
                    "", fx(() -> ((TextArea) h.stage.getScene().lookup("#ai-prompt")).getText()));
        }
    }

    private static ComboBox<EditorTypeface> editorTypefaceControl(Stage preferences) {
        return (ComboBox<EditorTypeface>) preferences.getScene().lookup("#editor-typeface-select");
    }
}
