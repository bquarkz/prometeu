package p.studio.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Orientation;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.layout.Region;
import javafx.scene.layout.HBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Polygon;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.shape.SVGPath;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.stage.Screen;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.ProjectLocalStudioSetup.EditorIndentationSetup;
import p.studio.api.project.*;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentRef;
import p.studio.api.project.ProjectLocalStudioState.CodeDocumentsState;
import p.studio.api.project.ProjectLocalStudioState.CodeEditorState;
import p.studio.api.session.*;
import p.studio.app.compiler.CompilerProjectBundledSources;
import p.studio.app.compiler.CompilerProjectSolution;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.execution.DefaultExecutionSession;
import p.studio.core.project.*;
import p.studio.core.session.DefaultProjectSessionFactory;
import p.studio.core.session.LspLifecyclePort;
import p.studio.core.session.ProjectAgentConnection;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.window.*;

import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

import static p.studio.app.StudioDesktopWindowSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopEditorSupport.*;

/** Arena, prefab and inspector behavior on real desktop stages. */
@Tag("integration")
class StudioArenasDesktopTest {
    @TempDir Path temporary;
    private final StudioDesktopWindowSupport support = new StudioDesktopWindowSupport();
    @BeforeAll static void start() throws Exception { startFx(); }
    @AfterAll static void end() { endFx(); }

    private static List<String> behaviourNames(ScrollPane inspector) {
        var list = (javafx.scene.layout.VBox) inspector.getContent().lookupAll(".arena-section").stream()
                .map(TitledPane.class::cast).map(TitledPane::getContent)
                .filter(content -> "inspected-behaviours".equals(content.getId())).findFirst().orElseThrow();
        return list.getChildren().stream().filter(n -> n instanceof javafx.scene.layout.HBox)
                .map(n -> ((Label) n.lookup(".label")).getText()).toList();
    }

    private static SplitPane openPrefabWorkspace(Stage stage) throws Exception {
        var tabs = fx(() -> (TabPane) stage.getScene().lookup("#project-tabs"));
        await(() -> fx(() -> "prefabs-tab".equals(tabs.getSelectionModel().getSelectedItem().getId())));
        return fx(() -> (SplitPane) tabs.getSelectionModel().getSelectedItem().getContent());
    }

    private static SplitPane selectArenas(Stage stage) throws Exception {
        return fx(() -> {
            var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
            var tab = tabs.getTabs().stream().filter(t -> "arenas-tab".equals(t.getId())).findFirst().orElseThrow();
            tabs.getSelectionModel().select(tab);
            return (SplitPane) tab.getContent();
        });
    }

    @Test void spriteChooserSelectsVisualMembersAndCancelKeepsDraftUnchanged() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var root = temporary.resolve("beacon-sprite-chooser");
        BeaconWorkshopFixture.extract(root, mapper);
        Files.writeString(root.resolve("src/game/vector_fixture.pbs"), """
                import { Vec2Def } from @core:math;
                [Behaviour(name="OffsetFixture")] rom OffsetFixtureDef {
                    [Field(label_en="Offset")] [Vec2] displacement: Vec2Def;
                }
                [BehaviourUI(name="OffsetUIFixture")] rom OffsetUIFixtureDef {
                    [Field(label_en="Offset")] [Vec2] displacement: Vec2Def;
                }
                """);
        var path = root.resolve("scenes/Beacon Workshop.json");
        var scene = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(path.toFile());
        var added = scene.withArray("gameObjects").addObject();
        added.put("id", "chooser-test").put("name", "Chooser test");
        added.putArray("behaviours").add("SpriteRenderer");
        added.withArray("behaviours").add("OffsetFixture");
        var legacySprite = added.putObject("behaviourProperties").putObject("SpriteRenderer");
        legacySprite.putObject("tile").put("bank", "baec0001-2026-4000-8000-000000000004").put("member", "floor");
        legacySprite.putObject("palette").put("bank", "baec0001-2026-4000-8000-000000000004").put("member", "original:workshop");
        var indicator = scene.withArray("ui").get(0).withArray("children").get(0);
        var vectorUI = ((com.fasterxml.jackson.databind.node.ObjectNode) indicator).withArray("behaviours").addObject();
        vectorUI.put("id", "vector-ui-test").put("type", "OffsetUIFixture");
        vectorUI.putObject("properties"); vectorUI.putObject("references");
        mapper.writeValue(path.toFile(), scene);
        var project = catalog.openProject(root);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var packer = p.packer.Packer.bootstrap(mapper, event -> {});
             var operations = Executors.newSingleThreadExecutor()) {
            var executor = new ExecutorOperationExecutor(operations);
            var workspace = new p.studio.app.assets.FileAssetBatchWorkspace(mapper, packer.workspaceService(),
                    new p.studio.app.assets.AssetBudgetInspection(mapper, packer.workspaceService(), setups::load)::inspect);
            var authoring = new p.studio.core.assets.DefaultAssetAuthoringService(access, catalog, workspace, executor);
            try (var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, backend, access,
                     executor, p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, authoring);
             var h = support.launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            open(h, project);
            var inspector = selectArenaObject(h.stage(), "Beacon Workshop", "Chooser test");
            await(() -> fx(() -> inspector.lookup("#sprite-choose") instanceof Button button && !button.isDisabled()));
            fx(() -> {
                assertBehaviourAddHeader(inspector);
                var pane = (TitledPane) inspector.lookup("#behaviours-section");
                boolean expanded = pane.isExpanded();
                var add = (Button) inspector.lookup("#attach-behaviour");
                add.fire();
                add.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 1, 1, 1, 1, MouseButton.PRIMARY, 1,
                        false, false, false, false, false, false, false, false, false, true, null));
                assertEquals(expanded, pane.isExpanded());
                var picker = Window.getWindows().stream().filter(w -> w.isShowing() && w.getScene() != null
                        && w.getScene().lookup("#behaviour-search") != null).findFirst().orElseThrow();
                picker.hide();
                return null;
            });
            var arenaSplit = selectArenas(h.stage());
            var initialDividers = fx(arenaSplit::getDividerPositions);
            fx(() -> { arenaSplit.setDividerPositions(.45, .68); return null; });
            await(() -> fx(() -> inspector.getWidth() > 260));
            fx(() -> { assertBehaviourAddHeader(inspector); arenaSplit.setDividerPositions(initialDividers); return null; });
            foreground(h.stage());
            var addPoint = fx(() -> {
                inspector.setVvalue(0);
                var button = (Button) inspector.lookup("#attach-behaviour");
                var bounds = button.localToScreen(button.getBoundsInLocal());
                return new javafx.geometry.Point2D(bounds.getCenterX(), bounds.getCenterY());
            });
            fx(() -> { var robot = new javafx.scene.robot.Robot(); robot.mouseMove(addPoint); robot.mouseClick(MouseButton.PRIMARY); return null; });
            await(() -> fx(() -> Window.getWindows().stream().anyMatch(w -> w.isShowing() && w.getScene() != null
                    && w.getScene().lookup("#behaviour-search") != null)));
            fx(() -> {
                assertTrue(((TitledPane) inspector.lookup("#behaviours-section")).isExpanded());
                Window.getWindows().stream().filter(w -> w.isShowing() && w.getScene() != null
                        && w.getScene().lookup("#behaviour-search") != null).findFirst().orElseThrow().hide();
                return null;
            });
            for (boolean confirm : new boolean[] {false, true}) {
                Platform.runLater(() -> ((Button) inspector.lookup("#sprite-choose")).fire());
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(window -> window.isShowing()
                        && window.getScene() != null && window.getScene().lookup("#sprite-selection-dialog") != null)));
                var pane = fx(() -> (DialogPane) Window.getWindows().stream().filter(Window::isShowing)
                        .map(Window::getScene).filter(java.util.Objects::nonNull)
                        .map(s -> s.lookup("#sprite-selection-dialog")).filter(java.util.Objects::nonNull).findFirst().orElseThrow());
                await(() -> fx(() -> pane.lookup("#sprite-selection-bank") instanceof ComboBox<?> bank && !bank.isDisabled()));
                fx(() -> {
                    var bank = (ComboBox<p.studio.api.project.GameObjectDocument.BankOption>) pane.lookup("#sprite-selection-bank");
                    assertEquals(1, bank.getItems().size(), "Only published sprite banks are offered");
                    assertNull(bank.getValue(), "Legacy tileset selection is not offered or silently replaced");
                    assertTrue(pane.lookupButton(ButtonType.OK).isDisabled());
                    bank.setValue(bank.getItems().stream().filter(item -> item.id().toString().equals("baec0001-2026-4000-8000-000000000001")).findFirst().orElseThrow());
                    return null;
                });
                await(() -> fx(() -> pane.lookup("#sprite-selection-atlas") != null
                        && pane.lookupAll(".toggle-button").stream().anyMatch(node -> "sprite-selection-palette-original:workshop".equals(node.getId()))));
                fx(() -> {
                    ((ToggleButton) pane.lookupAll(".toggle-button").stream()
                            .filter(node -> "sprite-selection-palette-original:workshop".equals(node.getId())).findFirst().orElseThrow()).fire();
                    var atlas = (javafx.scene.canvas.Canvas) pane.lookup("#sprite-selection-atlas");
                    atlas.getOnMouseClicked().handle(new MouseEvent(MouseEvent.MOUSE_CLICKED, 500, 400, 500, 400, MouseButton.PRIMARY, 1,
                            false, false, false, false, false, false, false, false, false, true, null));
                    assertTrue(pane.lookupButton(ButtonType.OK).isDisabled(), "empty atlas space cannot be confirmed");
                    atlas.getOnMouseClicked().handle(new MouseEvent(MouseEvent.MOUSE_CLICKED, 260, 200, 260, 200, MouseButton.PRIMARY, 1,
                            false, false, false, false, false, false, false, false, false, true, null));
                    assertFalse(pane.lookupButton(ButtonType.OK).isDisabled(), "lower part of the 64×256 rack must be selectable");
                    var buttonType = pane.getButtonTypes().stream().filter(type -> type.getButtonData() ==
                            (confirm ? ButtonBar.ButtonData.OK_DONE : ButtonBar.ButtonData.CANCEL_CLOSE)).findFirst().orElseThrow();
                    ((Button) pane.lookupButton(buttonType)).fire();
                    return null;
                });
                await(() -> fx(() -> pane.getScene() == null || !pane.getScene().getWindow().isShowing()));
                if (!confirm) {
                    fx(() -> { assertFalse(inspector.lookup("#inspector-apply").isVisible()); return null; });
                    var unchanged = java.util.stream.StreamSupport.stream(mapper.readTree(path.toFile()).path("gameObjects").spliterator(), false)
                            .filter(object -> object.path("id").asText().equals("chooser-test")).findFirst().orElseThrow()
                            .path("behaviourProperties").path("SpriteRenderer");
                    assertEquals("baec0001-2026-4000-8000-000000000004", unchanged.path("tile").path("bank").asText());
                    assertEquals("floor", unchanged.path("tile").path("member").asText());
                }
            }
            await(() -> fx(() -> inspector.lookup("#inspector-apply").isVisible()));
            fx(() -> { ((Button) inspector.lookup("#inspector-apply")).fire(); return null; });
            await(() -> java.util.stream.StreamSupport.stream(mapper.readTree(path.toFile()).path("gameObjects").spliterator(), false)
                    .anyMatch(object -> object.path("id").asText().equals("chooser-test")
                            && object.path("behaviourProperties").path("SpriteRenderer").path("tile").path("member").asText().equals("equipment_rack")));
            var saved = mapper.readTree(path.toFile()).path("gameObjects");
            var chosen = java.util.stream.StreamSupport.stream(saved.spliterator(), false)
                    .filter(object -> object.path("id").asText().equals("chooser-test")).findFirst().orElseThrow()
                    .path("behaviourProperties").path("SpriteRenderer");
            assertEquals("equipment_rack", chosen.path("tile").path("member").asText());
            assertEquals("original:workshop", chosen.path("palette").path("member").asText());
            await(() -> fx(() -> inspector.lookup("#sprite-pivot") instanceof Button button && !button.isDisabled()));
            fx(() -> {
                var pivotX = (TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-x");
                pivotX.setText("-1");
                assertTrue(((Button) inspector.lookup("#inspector-apply")).isDisabled(), "Pivot coordinates must be nonnegative");
                pivotX.setText("0");
                return null;
            });
            for (var theme : List.of(Theme.DARK, Theme.LIGHT)) {
                changeFilesAppearance(h, theme, 1);
                fx(() -> {
                    var copyId = (Button) inspector.lookup("#inspected-copy-id");
                    assertEquals("chooser-test", copyId.getTooltip().getText());
                    copyId.fire();
                    assertEquals("chooser-test", javafx.scene.input.Clipboard.getSystemClipboard().getString());
                    assertNull(inspector.lookup("#inspected-id"));
                    assertNull(inspector.lookup("#inspected-arena"));
                    assertNull(inspector.lookup("#inspected-children"));
                    var sample = (Button) inspector.lookup("#sprite-choose");
                    assertEquals(sample.getWidth(), sample.getHeight(), 1.0);
                    assertTrue(sample.getWidth() <= 184);
                    var axisX = inspector.lookup("#behaviour-SpriteRenderer-pivot-x-axis");
                    var axisY = inspector.lookup("#behaviour-SpriteRenderer-pivot-y-axis");
                    assertNotNull(axisX); assertNotNull(axisY);
                    assertTrue(((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-x")).getWidth() >= 30);
                    assertTrue(((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-y")).getWidth() >= 30);
                    assertTrue(((TextField) inspector.lookup("#transform-x")).getWidth() >= 30);
                    assertEquals(((TextField) inspector.lookup("#transform-x")).getWidth(),
                            ((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-x")).getWidth(), 1.0);
                    assertEquals(((TextField) inspector.lookup("#transform-y")).getWidth(),
                            ((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-y")).getWidth(), 1.0);
                    assertEquals(axisX.localToScene(axisX.getBoundsInLocal()).getMinY(), axisY.localToScene(axisY.getBoundsInLocal()).getMinY(), 1);
                    assertTrue(inspector.lookup("#sprite-pivot").localToScene(inspector.lookup("#sprite-pivot").getBoundsInLocal()).getMinY()
                            > axisX.localToScene(axisX.getBoundsInLocal()).getMaxY());
                    return null;
                });
                fx(() -> { inspector.setVvalue(0); return null; });
                capture(h.stage(), "sprite-inspector-header-" + theme.name().toLowerCase());
                fx(() -> { inspector.setVvalue(1); return null; });
                capture(h.stage(), "sprite-inspector-" + theme.name().toLowerCase());
                Platform.runLater(() -> ((Button) inspector.lookup("#sprite-choose")).fire());
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(window -> window.isShowing()
                        && window.getScene() != null && window.getScene().lookup("#sprite-selection-dialog") != null)));
                var selectionPane = fx(() -> (DialogPane) Window.getWindows().stream().filter(Window::isShowing)
                        .map(Window::getScene).filter(java.util.Objects::nonNull)
                        .map(s -> s.lookup("#sprite-selection-dialog")).filter(java.util.Objects::nonNull).findFirst().orElseThrow());
                await(() -> fx(() -> selectionPane.lookupAll(".toggle-button").stream().anyMatch(node -> "sprite-selection-palette-original:workshop".equals(node.getId()))));
                capture(fx(() -> selectionPane.getScene().getWindow()), "sprite-atlas-" + theme.name().toLowerCase());
                fx(() -> {
                    assertTrue(selectionPane.getStyleClass().contains("studio-root"));
                    assertTrue(selectionPane.getStylesheets().stream().anyMatch(css -> css.endsWith(theme.dark() ? "dark.css" : "light.css")));
                    ((Button) selectionPane.lookupButton(ButtonType.CANCEL)).fire();
                    return null;
                });
                await(() -> fx(() -> selectionPane.getScene() == null || !selectionPane.getScene().getWindow().isShowing()));
                Platform.runLater(() -> ((Button) inspector.lookup("#sprite-pivot")).fire());
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(window -> window.isShowing()
                        && window.getScene() != null && window.getScene().lookup("#sprite-pivot-dialog") != null)));
                var pivotPane = fx(() -> (DialogPane) Window.getWindows().stream().filter(Window::isShowing)
                        .map(Window::getScene).filter(java.util.Objects::nonNull)
                        .map(s -> s.lookup("#sprite-pivot-dialog")).filter(java.util.Objects::nonNull).findFirst().orElseThrow());
                capture(fx(() -> pivotPane.getScene().getWindow()), "sprite-pivot-" + theme.name().toLowerCase());
                fx(() -> {
                    assertTrue(pivotPane.getStyleClass().contains("studio-root"));
                    assertTrue(pivotPane.getStylesheets().stream().anyMatch(css -> css.endsWith(theme.dark() ? "dark.css" : "light.css")));
                    assertNotNull(pivotPane.lookup("#sprite-pivot-marker"));
                    return null;
                });
                await(() -> fx(() -> ((Slider) pivotPane.lookup("#sprite-pivot-zoom")).getValue() < 4));
                fx(() -> { ((Slider) pivotPane.lookup("#sprite-pivot-zoom")).setValue(4); return null; });
                await(() -> fx(() -> {
                    var scroll = (ScrollPane) pivotPane.lookup("#sprite-pivot-scroll");
                    return scroll.getContent().getLayoutBounds().getHeight() > scroll.getViewportBounds().getHeight() + 100;
                }));
                for (var corner : List.of("topLeft", "topRight", "bottomLeft", "bottomRight")) {
                    int expectedX = corner.endsWith("Right") ? 63 : 0;
                    int expectedY = corner.startsWith("bottom") ? 255 : 0;
                    fx(() -> {
                        ((Button) pivotPane.lookup("#sprite-pivot-" + corner)).fire();
                        var text = ((Label) pivotPane.lookup("#sprite-pivot-position")).getText();
                        assertTrue(text.contains("(" + expectedX + ", " + expectedY + ")"), text);
                        return null;
                    });
                    if (expectedY == 255) await(() -> fx(() -> ((ScrollPane) pivotPane.lookup("#sprite-pivot-scroll")).getVvalue() > 0.9));
                    else await(() -> fx(() -> ((ScrollPane) pivotPane.lookup("#sprite-pivot-scroll")).getVvalue() < 0.1));
                }
                fx(() -> { ((Button) pivotPane.lookupButton(ButtonType.OK)).fire(); return null; });
                await(() -> fx(() -> pivotPane.getScene() == null || !pivotPane.getScene().getWindow().isShowing()));
            }
            await(() -> fx(() -> inspector.lookup("#behaviour-OffsetFixture-displacement-x") != null));
            fx(() -> {
                ((TextField) inspector.lookup("#behaviour-OffsetFixture-displacement-x")).setText("1.5");
                assertTrue(((Button) inspector.lookup("#inspector-apply")).isDisabled(), "Vec2 authoring accepts integers only");
                ((TextField) inspector.lookup("#behaviour-OffsetFixture-displacement-x")).setText("7");
                ((TextField) inspector.lookup("#behaviour-OffsetFixture-displacement-y")).setText("9");
                ((Button) inspector.lookup("#inspector-apply")).fire(); return null;
            });
            await(() -> java.util.stream.StreamSupport.stream(mapper.readTree(path.toFile()).path("gameObjects").spliterator(), false)
                    .anyMatch(object -> object.path("id").asText().equals("chooser-test")
                            && object.path("behaviourProperties").path("SpriteRenderer").path("pivot").path("x").asInt() == 63
                            && object.path("behaviourProperties").path("SpriteRenderer").path("pivot").path("y").asInt() == 255));
            var savedOffset = java.util.stream.StreamSupport.stream(mapper.readTree(path.toFile()).path("gameObjects").spliterator(), false)
                    .filter(object -> object.path("id").asText().equals("chooser-test")).findFirst().orElseThrow()
                    .path("behaviourProperties").path("OffsetFixture").path("displacement");
            assertEquals(7, savedOffset.path("x").asInt()); assertEquals(9, savedOffset.path("y").asInt());
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            fx(() -> {
                var sceneNode = tree.getRoot().getChildren().stream().filter(item -> "Beacon Workshop".equals(item.getValue())).findFirst().orElseThrow();
                sceneNode.setExpanded(true);
                var ui = sceneNode.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                var indicators = ui.getChildren().stream().filter(item -> "Beacon indicators".equals(item.getValue())).findFirst().orElseThrow();
                indicators.setExpanded(true);
                tree.getSelectionModel().select(indicators.getChildren().stream().filter(item -> "Beacon 1 status".equals(item.getValue())).findFirst().orElseThrow());
                return null;
            });
            await(() -> fx(() -> split.lookup("#ui-inspected-copy-id") != null
                    && split.lookup("#behaviours-section-title") != null));
            await(() -> fx(() -> split.lookup("#ui-behaviour-vector-ui-test-displacement-x") != null));
            fx(() -> {
                var copyId = (Button) split.lookup("#ui-inspected-copy-id");
                assertEquals("beacon_status_1", copyId.getTooltip().getText());
                copyId.fire();
                assertEquals("beacon_status_1", javafx.scene.input.Clipboard.getSystemClipboard().getString());
                assertNull(split.lookup("#ui-inspected-id"));
                assertBehaviourAddHeader(split);
                var pane = (TitledPane) split.lookup("#behaviours-section");
                boolean expanded = pane.isExpanded();
                ((Button) split.lookup("#attach-behaviour")).fire();
                assertEquals(expanded, pane.isExpanded());
                var picker = Window.getWindows().stream().filter(w -> w.isShowing() && w.getScene() != null
                        && w.getScene().lookup("#behaviour-search") != null).findFirst().orElseThrow();
                picker.hide();
                return null;
            });
            fx(() -> {
                ((TextField) split.lookup("#ui-behaviour-vector-ui-test-displacement-x")).setText("2.5");
                assertTrue(((Button) split.lookup("#inspector-apply")).isDisabled(), "UI Vec2 authoring accepts integers only");
                ((TextField) split.lookup("#ui-behaviour-vector-ui-test-displacement-x")).setText("3");
                ((TextField) split.lookup("#ui-behaviour-vector-ui-test-displacement-y")).setText("4");
                ((Button) split.lookup("#inspector-apply")).fire(); return null;
            });
            await(() -> mapper.readTree(path.toFile()).path("ui").get(0).path("children").get(0).path("behaviours").toString().contains("\"displacement\""));
            var savedUI = mapper.readTree(path.toFile()).path("ui").get(0).path("children").get(0).path("behaviours");
            var savedUIVector = java.util.stream.StreamSupport.stream(savedUI.spliterator(), false)
                    .filter(item -> item.path("id").asText().equals("vector-ui-test")).findFirst().orElseThrow()
                    .path("vectors").path("displacement");
            assertEquals(3, savedUIVector.path("x").asInt()); assertEquals(4, savedUIVector.path("y").asInt());
            }
        }
    }

    private static void assertBehaviourAddHeader(javafx.scene.Parent root) {
        var add = (Button) root.lookup("#attach-behaviour");
        var title = root.lookup("#behaviours-section-title");
        assertNotNull(add); assertNotNull(title);
        assertTrue(add.getText() == null || add.getText().isEmpty());
        assertNotNull(add.getTooltip()); assertFalse(add.getAccessibleText().isBlank());
        var header = (HBox) add.getParent();
        assertEquals(header.getWidth(), add.getBoundsInParent().getMaxX(), 1.0, "Add is anchored to the right of the header");
        assertTrue(add.localToScene(add.getBoundsInLocal()).getMinX() >= title.localToScene(title.getBoundsInLocal()).getMaxX());
    }

    @Test void beaconWorkshopOpensBehaviourSourcesFromInspector() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var root = temporary.resolve("beacon-workshop");
        BeaconWorkshopFixture.extract(root, mapper);
        var project = catalog.openProject(root);
        var access = new ProjectAccessRegistry();
        var knowledge = new p.studio.app.compiler.CompilerProjectKnowledge(access, catalog, mapper);
        try (var operations = Executors.newSingleThreadExecutor();
             var backend = new p.studio.app.lsp.InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
             var sessions = new StudioApplicationConfiguration().projectSessionFactory(
                     new ProjectLocalStudioStateStore(mapper), setups, backend, access,
                     new ExecutorOperationExecutor(operations), p.studio.api.automation.AutomationConnectionLifecycle.none(),
                     p.studio.api.automation.AgentIntegrationPreparation.unavailable(), null, null, null);
             var h = support.launch(catalog, known, setups, windows, noRuntimeSettings(), null, sessions)) {
            open(h, project);
            var inspector = selectWorkshopRobot(h.stage());
            await(() -> fx(() -> inspector.lookup("#open-behaviour-source-RobotActor") instanceof Button button
                    && !button.isDisabled()));
            fx(() -> { assertDangerIcon(inspector, "#remove-behaviour-RobotActor"); return null; });
            fx(() -> { ((Button) inspector.lookup("#open-behaviour-source-RobotActor")).fire(); return null; });
            await(() -> fx(() -> activeDocumentReady(h.stage(), "actors.pbs", "Project /")));
            var actors = Files.readString(root.resolve("src/game/actors.pbs"));
            fx(() -> {
                var editor = activeDocumentEditor(h.stage());
                assertEquals(actors.indexOf("RobotActor", actors.indexOf("declare struct RobotActor")),
                        editorCall(editor, "getCaretPosition"));
                return null;
            });

            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            var arena = fx(() -> tree.getRoot().getChildren().stream()
                    .filter(item -> "Beacon Workshop".equals(item.getValue())).findFirst().orElseThrow());
            fx(() -> { arena.setExpanded(true); return null; });
            await(() -> fx(() -> arena.getChildren().stream().anyMatch(item -> "UI".equals(item.getValue()))));
            fx(() -> {
                var ui = arena.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                var indicators = ui.getChildren().stream().filter(item -> "Beacon indicators".equals(item.getValue())).findFirst().orElseThrow();
                indicators.setExpanded(true);
                tree.getSelectionModel().select(indicators.getChildren().stream()
                        .filter(item -> "Beacon 1 status".equals(item.getValue())).findFirst().orElseThrow());
                return null;
            });
            var workshopUI = ProjectSceneFiles.list(root).getFirst().composition().ui().getFirst().children().getFirst();
            String indicatorId = workshopUI.behaviours().stream().filter(behaviour -> "BeaconIndicatorUI".equals(behaviour.type()))
                    .findFirst().orElseThrow().id();
            String indicatorButton = "#open-behaviour-ui-source-" + indicatorId;
            await(() -> fx(() -> split.lookup(indicatorButton) instanceof Button button && !button.isDisabled()));
            fx(() -> { assertDangerIcon(split, "#remove-behaviour-ui-" + indicatorId); return null; });
            fx(() -> { ((Button) split.lookup(indicatorButton)).fire(); return null; });
            await(() -> fx(() -> activeDocumentReady(h.stage(), "main.pbs", "Project /")));
            var main = Files.readString(root.resolve("src/game/main.pbs"));
            fx(() -> {
                assertEquals(main.indexOf("BeaconIndicatorUI", main.indexOf("declare struct BeaconIndicatorUI")),
                        editorCall(activeDocumentEditor(h.stage()), "getCaretPosition"));
                return null;
            });

            selectArenas(h.stage());
            String glyphButton = "#open-behaviour-ui-source-2cfb2ae5-af3c-3f56-8f21-9c2ea953474d";
            await(() -> fx(() -> split.lookup(glyphButton) instanceof Button button && !button.isDisabled()));
            fx(() -> { ((Button) split.lookup(glyphButton)).fire(); return null; });
            await(() -> fx(() -> documentLocation(h.stage()).equals("Core / scene/ui/main.pbs")
                    && visibleInWindow(activeDocumentEditor(h.stage()))));
            fx(() -> {
                var editor = activeDocumentEditor(h.stage());
                var text = editorText(editor);
                assertEquals(text.indexOf("GlyphUI", text.indexOf("declare struct GlyphUI")),
                        editorCall(editor, "getCaretPosition"));
                assertFalse((Boolean) editorCall(editor, "isEditable"));
                return null;
            });

            var terminal = selectArenaObject(h.stage(), "Beacon Workshop", "Beacon 1");
            await(() -> fx(() -> terminal.lookup("#open-prefab") instanceof Button button && button.isVisible()));
            fx(() -> { ((Button) terminal.lookup("#open-prefab")).fire(); return null; });
            var prefab = openPrefabWorkspace(h.stage());
            await(() -> fx(() -> prefab.lookup("#open-behaviour-source-BeaconActor") instanceof Button button
                    && !button.isDisabled()));
            fx(() -> { ((Button) prefab.lookup("#open-behaviour-source-BeaconActor")).fire(); return null; });
            await(() -> fx(() -> activeDocumentReady(h.stage(), "actors.pbs", "Project /")
                    && hasCollapsedCaretAt(activeDocumentEditor(h.stage()),
                            actors.indexOf("BeaconActor", actors.indexOf("declare struct BeaconActor")))));
            fx(() -> {
                assertEquals(actors.indexOf("BeaconActor", actors.indexOf("declare struct BeaconActor")),
                        editorCall(activeDocumentEditor(h.stage()), "getCaretPosition"));
                return null;
            });
        }
    }

    @Test void inspectorReordersAndCollapsesBehaviours() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Ordering", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        Files.writeString(project.rootPath().resolve("src/ordering.pbs"), """
                [Behaviour(name="First")] rom FirstDef { [Field(initial=4)] value: int; }
                [Behaviour(name="Second")] rom SecondDef { [Field(initial=5)] value: int; }
                [Behaviour(name="Third")] rom ThirdDef { [Field(initial=6)] value: int; }
                [BehaviourUI(name="OneUI")] rom OneUIDef { [Field(initial=4)] value: int; }
                [BehaviourUI(name="TwoUI")] rom TwoUIDef { [Field(initial=5)] value: int; }
                [BehaviourUI(name="ThreeUI")] rom ThreeUIDef { [Field(initial=6)] value: int; }
                """);
        var scene = ProjectSceneFiles.create(project.rootPath(), "Board");
        scene.add(null, "board", "Board object");
        for (String name : List.of("First", "Second", "Third")) scene.attach("board", name);
        var prefabs = new ProjectPrefabFiles(project.rootPath());
        var prefab = prefabs.create("Fixture");
        var prefabDocument = prefabs.open(prefab);
        var prefabRootId = prefabDocument.load().getFirst().id();
        for (String name : List.of("First", "Second", "Third")) prefabDocument.attach(prefabRootId, name);
        var attachments = List.of(
                new EditorScene.BehaviourUI("one", "OneUI", null, Map.of(), Map.of()),
                new EditorScene.BehaviourUI("two", "TwoUI", null, Map.of(), Map.of()),
                new EditorScene.BehaviourUI("three", "ThreeUI", null, Map.of(), Map.of()));
        scene.setUI(List.of(new EditorScene.GameObjectUI("panel", "Panel", 0, 0, 40, 40,
                EditorScene.UIPoint.TOP_LEFT, EditorScene.UIPoint.TOP_LEFT, attachments, List.of())));
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var inspector = selectArenaObject(h.stage(), "Board", "Board object");
            var split = selectArenas(h.stage());
            fx(() -> { split.setDividerPositions(.40, .65); return null; });
            await(() -> fx(() -> inspector.lookup("#toggle-behaviour-First") instanceof Button
                    && inspector.lookup("#behaviour-First-value") instanceof TextField));
            fx(() -> {
                var input = (TextField) inspector.lookup("#behaviour-First-value");
                input.setText("9");
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertFalse(input.getParent().isVisible());
                assertEquals("+", ((Button) inspector.lookup("#toggle-behaviour-First")).getText());
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertEquals("9", input.getText());
                assertNotNull(inspector.lookup("#open-behaviour-source-First"));
                assertNotNull(inspector.lookup("#remove-behaviour-First"));
                for (String type : List.of("First", "Second", "Third"))
                    ((Button) inspector.lookup("#toggle-behaviour-" + type)).fire();
                return null;
            });
            dragBehaviour(h.stage(), inspector, "#drag-behaviour-header-First", "#behaviour-header-Third", true);
            assertEquals(List.of("First", "Second", "Third"), scene.load().getFirst().behaviours());
            fx(() -> {
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertEquals("9", ((TextField) inspector.lookup("#behaviour-First-value")).getText());
                ((TextField) inspector.lookup("#behaviour-First-value")).setText("4");
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                return null;
            });
            dragBehaviour(h.stage(), inspector, "#drag-behaviour-header-First", "#behaviour-header-Third", true);
            await(() -> scene.load().getFirst().behaviours().equals(List.of("Second", "Third", "First")));
            await(() -> fx(() -> behaviourNames(inspector).equals(List.of("Second", "Third", "First"))));
            fx(() -> {
                assertEquals("+", ((Button) inspector.lookup("#toggle-behaviour-First")).getText());
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertEquals("4", ((TextField) inspector.lookup("#behaviour-First-value")).getText());
                return null;
            });

            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            fx(() -> {
                var arena = tree.getRoot().getChildren().stream().filter(item -> "Board".equals(item.getValue())).findFirst().orElseThrow();
                var ui = arena.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                tree.getSelectionModel().select(ui.getChildren().getFirst());
                return null;
            });
            await(() -> fx(() -> inspector.lookup("#toggle-behaviour-ui-one") instanceof Button
                    && inspector.lookup("#ui-behaviour-one-value") instanceof TextField));
            fx(() -> {
                var input = (TextField) inspector.lookup("#ui-behaviour-one-value");
                input.setText("9");
                ((Button) inspector.lookup("#toggle-behaviour-ui-one")).fire();
                assertFalse(input.getParent().getParent().isVisible());
                ((Button) inspector.lookup("#toggle-behaviour-ui-one")).fire();
                assertEquals("9", input.getText());
                input.setText("4");
                for (String id : List.of("one", "two", "three"))
                    ((Button) inspector.lookup("#toggle-behaviour-ui-" + id)).fire();
                return null;
            });
            dragBehaviour(h.stage(), inspector, "#drag-behaviour-ui-header-one", "#behaviour-ui-header-three", true);
            await(() -> scene.composition().ui().getFirst().behaviours().stream().map(EditorScene.BehaviourUI::id)
                    .toList().equals(List.of("two", "three", "one")));
            await(() -> fx(() -> inspector.lookup("#toggle-behaviour-ui-one") instanceof Button button
                    && "+".equals(button.getText())));

            var prefabSplit = selectPrefabs(h.stage());
            await(() -> fx(() -> prefabSplit.lookup("#toggle-behaviour-Third") instanceof Button button
                    && !button.isDisabled()));
            fx(() -> {
                prefabSplit.setDividerPositions(.40, .65);
                for (String type : List.of("First", "Second", "Third"))
                    ((Button) prefabSplit.lookup("#toggle-behaviour-" + type)).fire();
                return null;
            });
            dragBehaviour(h.stage(), prefabSplit, "#drag-behaviour-header-Third", "#behaviour-header-First", false);
            await(() -> prefabDocument.load().getFirst().behaviours().equals(List.of("Third", "First", "Second")));
            closeProject(h);
            open(h, project);
            assertEquals(List.of("Second", "Third", "First"), scene.load().getFirst().behaviours());
            assertEquals(List.of("two", "three", "one"),
                    scene.composition().ui().getFirst().behaviours().stream().map(EditorScene.BehaviourUI::id).toList());
            assertEquals(List.of("Third", "First", "Second"), prefabs.open(prefab).load().getFirst().behaviours());
        }
    }

    private static void dragBehaviour(Stage stage, Parent inspector, String handleSelector, String targetSelector,
                                      boolean after) throws Exception {
        foreground(stage);
        var points = fx(() -> {
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            var handle = inspector.lookup(handleSelector);
            var target = inspector.lookup(targetSelector);
            assertNotNull(handle, handleSelector);
            assertNotNull(target, targetSelector);
            var handleBounds = handle.localToScreen(handle.getBoundsInLocal());
            var targetBounds = target.localToScreen(target.getBoundsInLocal());
            assertNotNull(handleBounds, handleSelector);
            assertNotNull(targetBounds, targetSelector);
            return List.of(new javafx.geometry.Point2D(handleBounds.getCenterX(), handleBounds.getCenterY()),
                    new javafx.geometry.Point2D(targetBounds.getCenterX(),
                            after ? targetBounds.getMaxY() - 3 : targetBounds.getMinY() + 3));
        });
        StudioDesktopRobotSupport.dragDivider(points.getFirst(), points.getLast());
    }

    @Test void beaconWorkshopValidatesUIReferencesAtTheirFields() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var root = temporary.resolve("workshop-validation");
        BeaconWorkshopFixture.extract(root, mapper);
        var source = root.resolve("src/game/main.pbs");
        var text = Files.readString(source);
        var glyphReference = "[BehaviourRef(target=\"GlyphUI\")] glyph: int;";
        assertTrue(text.contains(glyphReference));
        Files.writeString(source, text.replace(glyphReference, glyphReference
                + "\n    [BehaviourRef(target=\"GlyphUI\", allowMissing=true)] peer: int;"));
        var scenePath = root.resolve("scenes/Beacon Workshop.json");
        var json = mapper.readTree(scenePath.toFile());
        var firstStatus = json.path("ui").get(0).path("children").get(0);
        var indicator = firstStatus.path("behaviours").findValuesAsText("type");
        assertTrue(indicator.contains("BeaconIndicatorUI"));
        for (var behaviour : firstStatus.path("behaviours")) {
            if ("BeaconIndicatorUI".equals(behaviour.path("type").asText())) {
                ((com.fasterxml.jackson.databind.node.ObjectNode) behaviour).putObject("references");
            }
        }
        mapper.writeValue(scenePath.toFile(), json);
        var scene = ProjectSceneFiles.list(root).getFirst();
        var component = scene.composition().ui().getFirst().children().getFirst();
        var attachment = component.behaviours().stream().filter(behaviour -> "BeaconIndicatorUI".equals(behaviour.type()))
                .findFirst().orElseThrow();
        String id = attachment.id();
        String glyphId = component.behaviours().stream().filter(behaviour -> "GlyphUI".equals(behaviour.type()))
                .findFirst().orElseThrow().id();
        String indicatorBlock = "#ui-behaviour-block-" + id;
        String glyphBlock = "#ui-behaviour-block-" + glyphId;
        String terminal = "#ui-behaviour-" + id + "-terminal";
        String glyph = "#ui-behaviour-" + id + "-glyph";
        String terminalError = "#ui-error-" + id + "-terminal";
        String glyphError = "#ui-error-" + id + "-glyph";
        String peerError = "#ui-error-" + id + "-peer";
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            var project = catalog.openProject(root);
            open(h, project);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> tree.getRoot().getChildren().stream()
                    .anyMatch(item -> "Beacon Workshop".equals(item.getValue()))));
            var arena = fx(() -> tree.getRoot().getChildren().stream()
                    .filter(item -> "Beacon Workshop".equals(item.getValue())).findFirst().orElseThrow());
            fx(() -> { arena.setExpanded(true); return null; });
            await(() -> fx(() -> arena.getChildren().stream().anyMatch(item -> "UI".equals(item.getValue()))));
            fx(() -> {
                var ui = arena.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                var indicators = ui.getChildren().stream()
                        .filter(item -> "Beacon indicators".equals(item.getValue())).findFirst().orElseThrow();
                indicators.setExpanded(true);
                tree.getSelectionModel().select(indicators.getChildren().stream()
                        .filter(item -> "Beacon 1 status".equals(item.getValue())).findFirst().orElseThrow());
                return null;
            });
            await(() -> fx(() -> split.lookup(terminalError) != null && split.lookup(glyphError) != null
                    && split.lookup(peerError) != null));
            fx(() -> {
                assertTrue(split.lookup(terminalError).isVisible());
                assertTrue(split.lookup(glyphError).isVisible());
                assertFalse(split.lookup(peerError).isVisible());
                assertFalse(split.lookup("#ui-error-x").isVisible());
                assertFalse(split.lookup("#ui-error-y").isVisible());
                assertFalse(split.lookup("#ui-error-width").isVisible());
                assertFalse(split.lookup("#ui-error-height").isVisible());
                assertHatchedBehaviour(split, indicatorBlock, true);
                assertHatchedBehaviour(split, glyphBlock, false);
                assertFalse(((Button) split.lookup("#attach-behaviour")).isDisabled());
                ((TextField) split.lookup("#ui-width")).setText("-1");
                assertTrue(split.lookup("#ui-error-width").isVisible());
                assertTrue(split.lookup(terminalError).isVisible());
                assertTrue(split.lookup(glyphError).isVisible());
                ((TextField) split.lookup("#ui-width")).setText(Integer.toString(component.width()));
                assertFalse(split.lookup("#ui-error-width").isVisible());
                selectReference((ComboBox<?>) split.lookup(terminal), "[beacon1]");
                assertFalse(split.lookup(terminalError).isVisible());
                assertTrue(split.lookup(glyphError).isVisible());
                assertHatchedBehaviour(split, indicatorBlock, true);
                assertTrue(((Button) split.lookup("#inspector-apply")).isDisabled());
                selectReference((ComboBox<?>) split.lookup(glyph), "[beacon_status_1]");
                assertFalse(split.lookup(glyphError).isVisible());
                assertHatchedBehaviour(split, indicatorBlock, false);
                ((TextField) split.lookup("#ui-width")).setText("-1");
                assertTrue(split.lookup("#ui-error-width").isVisible());
                assertHatchedBehaviour(split, indicatorBlock, false);
                assertHatchedBehaviour(split, glyphBlock, false);
                ((TextField) split.lookup("#ui-width")).setText(Integer.toString(component.width()));
                assertFalse(((Button) split.lookup("#inspector-apply")).isDisabled());
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> {
                var saved = scene.composition().ui().getFirst().children().getFirst().behaviours().stream()
                        .filter(behaviour -> behaviour.id().equals(id)).findFirst().orElseThrow();
                return "beacon1".equals(saved.references().getOrDefault("terminal",
                        new EditorScene.BehaviourReferenceTarget(null)).objectId())
                        && "beacon_status_1".equals(saved.references().getOrDefault("glyph",
                        new EditorScene.BehaviourReferenceTarget(null)).objectId());
            });
            closeProject(h);
            open(h, project);
            var saved = ProjectSceneFiles.list(root).getFirst().composition().ui().getFirst().children().getFirst().behaviours().stream()
                    .filter(behaviour -> behaviour.id().equals(id)).findFirst().orElseThrow();
            assertEquals("beacon1", saved.references().get("terminal").objectId());
            assertEquals("beacon_status_1", saved.references().get("glyph").objectId());
            assertFalse(saved.references().containsKey("peer"));
        }
    }

    private static void assertHatchedBehaviour(javafx.scene.Parent container, String selector, boolean expected) {
        container.applyCss();
        var block = (javafx.scene.layout.Region) container.lookup(selector);
        assertNotNull(block, selector);
        var invalid = javafx.css.PseudoClass.getPseudoClass("invalid");
        assertEquals(expected, block.getPseudoClassStates().contains(invalid), selector);
        if (expected) {
            assertNotNull(block.getBackground(), selector);
            var paint = block.getBackground().getFills().getFirst().getFill();
            var gradient = assertInstanceOf(javafx.scene.paint.LinearGradient.class, paint, selector);
            assertEquals(javafx.scene.paint.CycleMethod.REPEAT, gradient.getCycleMethod(), selector);
            assertTrue(gradient.getStops().stream().map(javafx.scene.paint.Stop::getColor)
                    .anyMatch(color -> color.getRed() > color.getGreen() && color.getRed() > color.getBlue()), selector);
        }
    }

    private static void selectReference(ComboBox<?> choice, String suffix) {
        for (int i = 0; i < choice.getItems().size(); i++) {
            if (choice.getItems().get(i).toString().contains(suffix)) {
                choice.getSelectionModel().select(i);
                return;
            }
        }
        fail("Reference not found " + suffix + " in " + choice.getItems());
    }

    private static void assertDangerIcon(javafx.scene.Parent container, String selector) {
        container.applyCss();
        var button = (Button) container.lookup(selector);
        assertNotNull(button, selector);
        var icon = (javafx.scene.layout.Region) button.lookup(".arena-icon");
        assertNotNull(icon);
        var color = (javafx.scene.paint.Color) icon.getBackground().getFills().getFirst().getFill();
        assertTrue(color.getRed() > color.getGreen() && color.getRed() > color.getBlue(), color.toString());
    }

    @Test void beaconWorkshopShowsRobotBehavioursBeforePlay() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var root = temporary.resolve("beacon-workshop");
        BeaconWorkshopFixture.extract(root, mapper);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            var project = catalog.openProject(root);
            open(h, project);
            var inspector = selectWorkshopRobot(h.stage());
            String selector = "#behaviour-RobotActor-inputBufferTicks";
            await(() -> fx(() -> inspector.lookup(selector) instanceof TextField));
            fx(() -> {
                assertEquals(List.of("RobotActor"), behaviourNames(inspector));
                var field = (TextField) inspector.lookup(selector);
                assertEquals("4", field.getText());
                field.setText("8");
                ((Button) inspector.lookup("#inspector-apply")).fire();
                return null;
            });
            var scene = ProjectSceneFiles.list(root).getFirst();
            var key = new EditorScene.PropertyKey("RobotActor", "inputBufferTicks");
            await(() -> scene.load().stream().filter(o -> o.id().equals("robot")).findFirst().orElseThrow()
                    .properties().get(key).value() == 8);
            closeProject(h);
            open(h, project);
            var reopened = selectWorkshopRobot(h.stage());
            await(() -> fx(() -> reopened.lookup(selector) instanceof TextField field && "8".equals(field.getText())));
        }
    }

    static ScrollPane selectWorkshopRobot(Stage stage) throws Exception {
        return selectArenaObject(stage, "Beacon Workshop", "Robot");
    }

    private static void addOnlyAvailableBehaviour(ScrollPane inspector) throws Exception {
        var picker = openBehaviourPicker(inspector);
        await(() -> fx(() -> ((ListView<?>) picker.getScene().lookup("#behaviour-results")).getItems().size() == 1));
        fx(() -> { ((Button) picker.getScene().lookup("#behaviour-confirm")).fire(); return null; });
    }

    private static Window openBehaviourPicker(ScrollPane inspector) throws Exception {
        await(() -> fx(() -> inspector.lookup("#attach-behaviour") instanceof Button button && !button.isDisabled()));
        return fx(() -> {
            inspector.setVvalue(1);
            inspector.layout();
            ((Button) inspector.lookup("#attach-behaviour")).fire();
            return Window.getWindows().stream().filter(w -> w.isShowing() && w.getScene().lookup("#behaviour-search") != null)
                    .findFirst().orElseThrow();
        });
    }

    private static <T> TreeItem<T> gameplay(TreeItem<T> scene) {
        return scene.getChildren().stream().filter(child -> "Arena".equals(child.getValue())).findFirst().orElse(scene);
    }

    @Test void createsAndReopensAUIOnlySceneComponent() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("UI fixture", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        Files.writeString(project.rootPath().resolve("src/status.pbs"), """
                [BehaviourUI(name="Status")] rom StatusDef {
                    [Stepper] [Field(initial=4)] value: int;
                    [BehaviourRef(target="Status", allowMissing=true)] peer: int;
                    [BehaviourRef(target="ArenaOnly", allowMissing=true)] terminal: int;
                }
                [Behaviour(name="ArenaOnly")] rom ArenaOnlyDef {}
                """);
        var scene = ProjectSceneFiles.create(project.rootPath(), "HUD");
        scene.add(null, "arena-object", "Arena object");
        scene.attach("arena-object", "ArenaOnly");
        var assets = Files.createDirectories(project.rootPath().resolve("assets"));
        Files.writeString(Files.createDirectories(assets.resolve(".prometeu")).resolve("index.json"), """
                {"assets":[{"asset_id":3,"asset_uuid":"00000000-0000-0000-0000-000000000001","root":"hud","included_in_build":true},
                {"asset_id":4,"asset_uuid":"00000000-0000-0000-0000-000000000002","root":"alternate","included_in_build":true}]}
                """);
        Files.writeString(Files.createDirectories(assets.resolve("hud")).resolve("asset.json"), """
                {"type":"glyph_bank","asset_uuid":"00000000-0000-0000-0000-000000000001",
                 "artifacts":[{"index":0,"artifact_id":"tile-id"}],
                 "output":{"pipeline":{"palettes":[{"index":0,"palette_id":"palette-id"}]}}}
                """);
        Files.writeString(Files.createDirectories(assets.resolve("alternate")).resolve("asset.json"), """
                {"type":"glyph_bank","asset_uuid":"00000000-0000-0000-0000-000000000002",
                 "artifacts":[{"index":0,"artifact_id":"other-tile"}],
                 "output":{"pipeline":{"palettes":[{"index":0,"palette_id":"other-palette"}]}}}
                """);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> tree.getRoot().getChildren().stream().anyMatch(item -> "HUD".equals(item.getValue()))));
            var row = fx(() -> tree.getRoot().getChildren().stream().filter(item -> "HUD".equals(item.getValue())).findFirst().orElseThrow());
            fx(() -> { row.setExpanded(true); return null; });
            await(() -> fx(() -> row.getChildren().stream().anyMatch(item -> "UI".equals(item.getValue()))));
            fx(() -> { tree.getSelectionModel().select(row.getChildren().stream()
                    .filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow()); return null; });
            hierarchyCommand(split, "newGameObjectUI");
            var dialog = chatDialog("ui-component-name");
            fx(() -> {
                ((TextField) dialog.getScene().lookup("#ui-component-name")).setText("Score");
                ((TextField) dialog.getScene().lookup("#ui-component-x")).setText("-4");
                ((Button) ((DialogPane) dialog.getScene().getRoot()).lookupButton(ButtonType.OK)).fire();
                return null;
            });
            await(() -> scene.composition().ui().size() == 1);
            assertEquals("Score", ProjectSceneFiles.list(project.rootPath()).getFirst().composition().ui().getFirst().name());
            assertEquals(-4, scene.composition().ui().getFirst().x());
            assertFalse(scene.deleteIfEmpty());
            await(() -> fx(() -> row.getChildren().stream().filter(item -> "UI".equals(item.getValue()))
                    .anyMatch(ui -> ui.getChildren().stream().anyMatch(item -> "Score".equals(item.getValue())))));
            fx(() -> {
                var ui = row.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                tree.getSelectionModel().select(ui.getChildren().getFirst());
                return null;
            });
            await(() -> fx(() -> split.lookup("#ui-transform-x") != null));
            fx(() -> {
                assertNull(split.lookup("#ui-layout-surface"));
                assertNull(split.lookup("#ui-layout-component"));
                var apply = (Button) split.lookup("#inspector-apply");
                ((TextField) split.lookup("#ui-width")).setText("-1");
                assertTrue(apply.isDisabled());
                ((TextField) split.lookup("#ui-width")).setText("12");
                ((TextField) split.lookup("#ui-height")).setText("14");
                ((TextField) split.lookup("#ui-transform-x")).setText("6");
                ((TextField) split.lookup("#ui-transform-y")).setText("6");
                ((ComboBox<EditorScene.UIPoint>) split.lookup("#ui-anchor")).setValue(EditorScene.UIPoint.BOTTOM_RIGHT);
                ((ComboBox<EditorScene.UIPoint>) split.lookup("#ui-pivot")).setValue(EditorScene.UIPoint.CENTER);
                apply.fire();
                return null;
            });
            await(() -> scene.composition().ui().getFirst().x() == 6 && scene.composition().ui().getFirst().y() == 6);
            await(() -> fx(() -> !tree.isDisabled()));
            assertEquals(12, scene.composition().ui().getFirst().width());
            assertEquals(14, scene.composition().ui().getFirst().height());
            assertEquals(EditorScene.UIPoint.BOTTOM_RIGHT, scene.composition().ui().getFirst().anchor());
            assertEquals(EditorScene.UIPoint.CENTER, scene.composition().ui().getFirst().pivot());
            assertTrue(fx(() -> selectedName(tree, "Score")));
            fx(() -> {
                var ui = row.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                tree.getSelectionModel().select(ui.getChildren().getFirst());
                return null;
            });
            var uiInspector = fx(() -> (ScrollPane) split.lookup("#game-object-inspector"));
            var behaviourPicker = openBehaviourPicker(uiInspector);
            await(() -> fx(() -> ((ListView<?>) behaviourPicker.getScene().lookup("#behaviour-results")).getItems().size() > 0));
            fx(() -> {
                ((TextField) behaviourPicker.getScene().lookup("#behaviour-search")).setText("GlyphUI");
                ((Button) behaviourPicker.getScene().lookup("#behaviour-confirm")).fire();
                return null;
            });
            for (var id : List.of("ui-choice-uiBank", "ui-choice-uiTile")) {
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(w -> w.isShowing() && w.getScene().lookup("#" + id) != null)));
                var choice = chatDialog(id);
                fx(() -> { ((Button) ((DialogPane) choice.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            }
            await(() -> scene.composition().ui().getFirst().behaviours().size() == 1);
            var glyph = scene.composition().ui().getFirst().behaviours().getFirst().glyph();
            assertEquals("tile-id", glyph.tile());
            assertEquals("palette-id", glyph.palette());
            fx(() -> {
                var ui = row.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                tree.getSelectionModel().select(ui.getChildren().getFirst());
                return null;
            });
            await(() -> fx(() -> split.lookup("#ui-glyph-0-bank") instanceof ComboBox<?> choice && !choice.isDisabled()));
            fx(() -> {
                var bank = (ComboBox<p.studio.api.project.GameObjectDocument.BankOption>) split.lookup("#ui-glyph-0-bank");
                assertEquals("tile-id", ((p.studio.api.project.GameObjectDocument.MemberOption)
                        ((ComboBox<?>) split.lookup("#ui-glyph-0-tile")).getValue()).id());
                assertEquals("palette-id", ((p.studio.api.project.GameObjectDocument.MemberOption)
                        ((ComboBox<?>) split.lookup("#ui-glyph-0-palette")).getValue()).id());
                bank.setValue(bank.getItems().stream().filter(item -> item.id().toString().endsWith("0002")).findFirst().orElseThrow());
                var tile = (ComboBox<?>) split.lookup("#ui-glyph-0-tile");
                tile.getSelectionModel().selectFirst();
                assertNull(split.lookup("#ui-glyph-0-anchor"));
                assertNull(split.lookup("#ui-glyph-0-pivot"));
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> scene.composition().ui().getFirst().behaviours().getFirst().glyph().tile().equals("other-tile"));
            await(() -> fx(() -> !tree.isDisabled()));
            var statusPicker = openBehaviourPicker(uiInspector);
            await(() -> fx(() -> ((ListView<?>) statusPicker.getScene().lookup("#behaviour-results")).getItems().size() >= 2));
            fx(() -> {
                var search = (TextField) statusPicker.getScene().lookup("#behaviour-search");
                search.setText("ArenaOnly");
                assertTrue(((ListView<?>) statusPicker.getScene().lookup("#behaviour-results")).getItems().isEmpty());
                search.setText("Status");
                ((Button) statusPicker.getScene().lookup("#behaviour-confirm")).fire();
                return null;
            });
            await(() -> scene.composition().ui().getFirst().behaviours().size() == 2);
            var statusId = scene.composition().ui().getFirst().behaviours().get(1).id();
            await(() -> fx(() -> split.lookup("#ui-behaviour-" + statusId + "-value") instanceof TextField));
            fx(() -> {
                ((TextField) split.lookup("#ui-behaviour-" + statusId + "-value")).setText("8");
                ((Button) split.lookup("#ui-behaviour-" + statusId + "-value-increase")).fire();
                var peer = (ComboBox<?>) split.lookup("#ui-behaviour-" + statusId + "-peer");
                assertEquals(2, peer.getItems().size());
                assertTrue(peer.getItems().get(1).toString().contains("Score"));
                peer.getSelectionModel().select(1);
                var terminal = (ComboBox<?>) split.lookup("#ui-behaviour-" + statusId + "-terminal");
                assertEquals(2, terminal.getItems().size());
                assertTrue(terminal.getItems().get(1).toString().contains("[arena-object]"));
                terminal.getSelectionModel().select(1);
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> Integer.valueOf(9).equals(scene.composition().ui().getFirst().behaviours().get(1).properties().get("value")));
            closeProject(h);
            var parentUI = scene.composition().ui().getFirst();
            var point = EditorScene.UIPoint.TOP_LEFT;
            var childGlyph = new EditorScene.BehaviourUI("child-glyph", "GlyphUI", parentUI.behaviours().getFirst().glyph(), Map.of(), Map.of());
            var childUI = new EditorScene.GameObjectUI("child-ui", "Nested UI", 0, 0, 8, 8, point, point, List.of(childGlyph), List.of());
            scene.setUI(List.of(new EditorScene.GameObjectUI(parentUI.id(), parentUI.name(), parentUI.x(), parentUI.y(),
                    parentUI.width(), parentUI.height(), parentUI.anchor(), parentUI.pivot(), parentUI.behaviours(), List.of(childUI))));
            open(h, project);
            var reopened = ProjectSceneFiles.list(project.rootPath()).getFirst().composition().ui().getFirst();
            assertEquals(6, reopened.x());
            assertEquals(EditorScene.UIPoint.CENTER, reopened.pivot());
            assertEquals("other-tile", reopened.behaviours().getFirst().glyph().tile());
            assertEquals("other-palette", reopened.behaviours().getFirst().glyph().palette());
            assertTrue(reopened.behaviours().getFirst().glyph().bank().toString().endsWith("0002"));
            assertEquals(statusId, reopened.behaviours().get(1).id());
            assertEquals(9, reopened.behaviours().get(1).properties().get("value"));
            assertEquals(reopened.id(), reopened.behaviours().get(1).references().get("peer").objectId());
            assertEquals("arena-object", reopened.behaviours().get(1).references().get("terminal").objectId());
            var reopenedSplit = selectArenas(h.stage());
            var reopenedTree = fx(() -> (TreeView<String>) reopenedSplit.lookup("#arena-hierarchy"));
            await(() -> fx(() -> reopenedTree.getRoot().getChildren().stream().anyMatch(item -> "HUD".equals(item.getValue()))));
            var reopenedRow = fx(() -> reopenedTree.getRoot().getChildren().stream().filter(item -> "HUD".equals(item.getValue())).findFirst().orElseThrow());
            fx(() -> { reopenedRow.setExpanded(true); return null; });
            await(() -> fx(() -> reopenedRow.getChildren().stream().anyMatch(item -> "UI".equals(item.getValue()))));
            fx(() -> {
                var ui = reopenedRow.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                ui.setExpanded(true);
                var parent = ui.getChildren().getFirst(); parent.setExpanded(true);
                assertEquals(List.of("Nested UI"), parent.getChildren().stream().map(TreeItem::getValue).toList());
                assertTrue(parent.getChildren().getFirst().isLeaf());
                reopenedTree.getSelectionModel().select(parent); return null;
            });
            await(() -> fx(() -> reopenedTree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance)
                    .map(TreeCell.class::cast).anyMatch(cell -> "Nested UI".equals(cell.getText()) && cell.getGraphic() != null)));
            fx(() -> {
                for (var entry : Map.of("UI", "arena-icon-arena", "Score", "arena-icon-object", "Nested UI", "arena-icon-object").entrySet()) {
                    var cell = reopenedTree.lookupAll(".tree-cell").stream().filter(TreeCell.class::isInstance).map(TreeCell.class::cast)
                            .filter(c -> entry.getKey().equals(c.getText())).findFirst().orElseThrow();
                    assertTrue(cell.getGraphic().getStyleClass().contains(entry.getValue()));
                }
                return null;
            });
            fx(() -> {
                var ui = reopenedRow.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                reopenedTree.getSelectionModel().select(ui.getChildren().getFirst().getChildren().getFirst()); return null;
            });
            await(() -> fx(() -> reopenedSplit.lookup("#remove-behaviour-ui-child-glyph") instanceof Button));
            fx(() -> {
                var ui = reopenedRow.getChildren().stream().filter(item -> "UI".equals(item.getValue())).findFirst().orElseThrow();
                reopenedTree.getSelectionModel().select(ui.getChildren().getFirst()); return null;
            });
            await(() -> fx(() -> reopenedSplit.lookup("#ui-transform-x") instanceof TextField field && "6".equals(field.getText())));
            await(() -> fx(() -> reopenedSplit.lookup("#ui-glyph-0-bank") instanceof ComboBox<?> choice && !choice.isDisabled()));
            fx(() -> {
                assertEquals("other-tile", ((p.studio.api.project.GameObjectDocument.MemberOption)
                        ((ComboBox<?>) reopenedSplit.lookup("#ui-glyph-0-tile")).getValue()).id());
                assertEquals("other-palette", ((p.studio.api.project.GameObjectDocument.MemberOption)
                        ((ComboBox<?>) reopenedSplit.lookup("#ui-glyph-0-palette")).getValue()).id());
                return null;
            });
            var originalGlyphId = reopened.behaviours().getFirst().id();
            var reopenedInspector = fx(() -> (ScrollPane) reopenedSplit.lookup("#game-object-inspector"));
            var addSecond = openBehaviourPicker(reopenedInspector);
            await(() -> fx(() -> ((ListView<?>) addSecond.getScene().lookup("#behaviour-results")).getItems().size() > 0));
            fx(() -> {
                ((TextField) addSecond.getScene().lookup("#behaviour-search")).setText("GlyphUI");
                ((Button) addSecond.getScene().lookup("#behaviour-confirm")).fire(); return null;
            });
            for (var id : List.of("ui-choice-uiBank", "ui-choice-uiTile")) {
                await(() -> fx(() -> Window.getWindows().stream().anyMatch(w -> w.isShowing() && w.getScene().lookup("#" + id) != null)));
                var choice = chatDialog(id);
                fx(() -> { ((Button) ((DialogPane) choice.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            }
            await(() -> scene.composition().ui().getFirst().behaviours().size() == 3);
            var addedId = scene.composition().ui().getFirst().behaviours().get(2).id();
            await(() -> fx(() -> reopenedSplit.lookup("#remove-behaviour-ui-" + addedId) instanceof Button b && !b.isDisabled()));
            fx(() -> {
                var action = (Button) reopenedSplit.lookup("#remove-behaviour-ui-" + addedId);
                var menu = openContextMenu(action.getParent());
                menu.getItems().stream().filter(item -> ("move-behaviour-ui-up-" + addedId).equals(item.getId())).findFirst().orElseThrow().fire();
                menu.hide(); return null;
            });
            await(() -> scene.composition().ui().getFirst().behaviours().get(1).id().equals(addedId));
            await(() -> fx(() -> reopenedSplit.lookup("#remove-behaviour-ui-" + addedId) instanceof Button b && !b.isDisabled()));
            fx(() -> {
                var action = (Button) reopenedSplit.lookup("#remove-behaviour-ui-" + addedId);
                assertTrue(action.getStyleClass().contains("arena-behaviour-remove"));
                var header = action.getParent(); assertTrue(header.getStyleClass().contains("arena-behaviour"));
                assertNotNull(header.lookup("#open-behaviour-ui-source-" + addedId));
                var name = (TextField) reopenedSplit.lookup("#ui-inspected-name");
                name.setText("Edited"); assertTrue(action.isDisabled()); name.setText("Score"); assertFalse(action.isDisabled());
                action.fire(); return null;
            });
            var cancel = chatDialog("arena-remove-behaviour-dialog");
            fx(() -> { ((Button) ((DialogPane) cancel.getScene().getRoot()).lookupButton(ButtonType.CANCEL)).fire(); return null; });
            assertEquals(3, scene.composition().ui().getFirst().behaviours().size());
            fx(() -> { ((Button) reopenedSplit.lookup("#remove-behaviour-ui-" + addedId)).fire(); return null; });
            var confirm = chatDialog("arena-remove-behaviour-dialog");
            fx(() -> { ((Button) ((DialogPane) confirm.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            await(() -> scene.composition().ui().getFirst().behaviours().size() == 2);
            assertEquals(originalGlyphId, scene.composition().ui().getFirst().behaviours().getFirst().id());
            assertEquals(statusId, scene.composition().ui().getFirst().behaviours().get(1).id());
            assertTrue(fx(() -> selectedName(reopenedTree, "Score")));
            fx(() -> {
                var gameplay = gameplay(reopenedRow); gameplay.setExpanded(true);
                reopenedTree.getSelectionModel().select(gameplay.getChildren().getFirst()); return null;
            });
            await(() -> fx(() -> reopenedSplit.lookup("#remove-behaviour-ArenaOnly") instanceof Button));
            fx(() -> {
                var action = (Button) reopenedSplit.lookup("#remove-behaviour-ArenaOnly");
                assertTrue(action.getParent().getStyleClass().contains("arena-behaviour"));
                assertTrue(action.getStyleClass().contains("arena-behaviour-remove"));
                assertNotNull(action.getParent().lookup("#open-behaviour-source-ArenaOnly"));
                return null;
            });
            closeProject(h); open(h, project);
            var finalAttachments = ProjectSceneFiles.list(project.rootPath()).getFirst().composition().ui().getFirst().behaviours();
            assertEquals(List.of(originalGlyphId, statusId), finalAttachments.stream().map(EditorScene.BehaviourUI::id).toList());
        }
    }

    private static ScrollPane selectArenaObject(Stage stage, String arenaName, String objectName) throws Exception {
        var split = selectArenas(stage);
        var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
        await(() -> fx(() -> tree.getRoot().getChildren().stream().anyMatch(item -> arenaName.equals(item.getValue()))));
        var arena = fx(() -> tree.getRoot().getChildren().stream()
                .filter(item -> arenaName.equals(item.getValue())).findFirst().orElseThrow());
        fx(() -> { arena.setExpanded(true); return null; });
        await(() -> fx(() -> gameplay(arena).getChildren().stream().anyMatch(item -> objectName.equals(item.getValue()))));
        return fx(() -> {
            tree.getSelectionModel().select(gameplay(arena).getChildren().stream().filter(item -> objectName.equals(item.getValue())).findFirst().orElseThrow());
            return (ScrollPane) split.lookup("#game-object-inspector");
        });
    }

    @Test void selectsOneTypedReferenceAcrossIdenticallyNamedPrefabOccurrences() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("References", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        Files.writeString(project.rootPath().resolve("src/references.pbs"), """
                [Behaviour(name="Reader")]
                rom ReaderDef {
                    [BehaviourRef(target="Peer", allowMissing=true)]
                    peer: int;
                    [BehaviourRef(target="Peer")]
                    required: int;
                }
                [Behaviour(name="Peer")]
                rom PeerDef {}
                """);
        var board = ProjectSceneFiles.create(project.rootPath(), "Board");
        board.add(null, "reader", "Reader");
        board.attach("reader", "Reader");
        board.add(null, "left", "Lamp");
        board.attach("left", "Peer");
        var prefab = board.createPrefab("left", "Lamp").getLast().prefab().asset();
        board.instantiatePrefab(null, "right", prefab);
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var pane = selectArenaObject(h.stage(), "Board", "Reader");
            String id = "#reference-Reader-peer";
            await(() -> fx(() -> pane.lookup(id) instanceof ComboBox<?>));
            fx(() -> {
                var choice = (ComboBox<?>) pane.lookup(id);
                assertEquals(List.of("No target", "Lamp [left]", "Lamp [right]"),
                        choice.getItems().stream().map(Object::toString).toList());
                var invalid = javafx.css.PseudoClass.getPseudoClass("invalid");
                var reader = pane.lookup("#remove-behaviour-Reader").getParent();
                assertTrue(reader.getPseudoClassStates().contains(invalid));
                var required = (ComboBox<?>) pane.lookup("#reference-Reader-required");
                required.getSelectionModel().select(0);
                assertFalse(reader.getPseudoClassStates().contains(invalid));
                choice.getSelectionModel().select(2);
                ((Button) pane.lookup("#inspector-apply")).fire();
                return null;
            });
            var key = new EditorScene.PropertyKey("Reader", "peer");
            await(() -> "right".equals(board.load().getFirst().references().get(key).value().objectId()));
            await(() -> fx(() -> pane.lookup(id) instanceof ComboBox<?> box && box.getValue() != null
                    && box.getValue().toString().equals("Lamp [right]") && !pane.lookup("#inspector-apply").isVisible()));
            var split = selectArenas(h.stage());
            fx(() -> { split.setDividerPositions(.45, .68); return null; });
            capture(h.stage(), "arena-behaviour-reference");
        }
    }

    @Test void composesBehaviourControlsAndPersistsTheSliderByItsSerializedKey() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var root = temporary.resolve("lights");
        Files.createDirectories(root.resolve("src/lights"));
        Files.copy(GameProjectFixture.sample("pong").resolve("prometeu.json"), root.resolve("prometeu.json"));
        writeInspectorProbes(root);
        var moduleCatalog = Files.createDirectories(root.resolve("src/lights/i18n")).resolve("pt-BR.properties");
        Files.writeString(moduleCatalog, "blink.ticks=Ticks por mudança\nblink.tip=Tempo entre mudanças\n");
        Files.writeString(root.resolve("src/controls.pbs"), """
                [Behaviour(name="Controls")]
                rom ControlsDef {
                    [Stepper] [Range(min=-5,max=5)] reversed: int = -1;
                    [Stepper] stepped: int = 3;
                    plain: int;
                }
                """);
        var arena = ProjectSceneFiles.create(root, "Board");
        arena.add(null, "lamp", "Lamp");
        arena.attach("lamp", "BlinkLight");
        arena.attach("lamp", "Controls");
        var location = root.resolve("scenes/Board.json").toFile();
        var schema = arena.behaviourCatalog().get("BlinkLight").fields().get("halfPeriodTicks");
        assertEquals("Ticks por mudança", schema.label(Locale.forLanguageTag("pt-BR"), "halfPeriodTicks"));
        assertEquals("Ticks per change", schema.label(Locale.FRENCH, "halfPeriodTicks"));
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            var project = catalog.openProject(root);
            open(h, project);
            var pane = selectArenaObject(h.stage(), "Board", "Lamp");
            String blink = "#behaviour-BlinkLight-halfPeriodTicks";
            await(() -> fx(() -> pane.lookup(blink + "-slider") instanceof Slider));
            fx(() -> {
                assertNull(pane.lookup(blink + "-increase"));
                assertInstanceOf(Slider.class, pane.lookup("#behaviour-Controls-reversed-slider"));
                assertNull(pane.lookup("#behaviour-Controls-reversed-increase"));
                assertNull(pane.lookup("#behaviour-Controls-plain-slider"));
                assertNull(pane.lookup("#behaviour-Controls-plain-increase"));
                ((Button) pane.lookup("#behaviour-Controls-stepped-increase")).fire();
                assertEquals("4", ((TextField) pane.lookup("#behaviour-Controls-stepped")).getText());
                var slider = (Slider) pane.lookup(blink + "-slider");
                var field = (TextField) pane.lookup(blink);
                assertEquals(30, slider.getValue());
                var apply = (Button) pane.lookup("#inspector-apply");
                field.setText("61");
                assertTrue(apply.isDisabled());
                field.setText("12");
                assertEquals(12, slider.getValue());
                slider.setValue(46.75);
                assertEquals("47", field.getText());
                assertEquals(47, slider.getValue());
                apply.fire();
                return null;
            });
            await(() -> mapper.readTree(location).at("/gameObjects/0/behaviourProperties/BlinkLight/halfPeriodTicks").asInt() == 47);
            closeProject(h);
            open(h, project);
            var reopened = selectArenaObject(h.stage(), "Board", "Lamp");
            await(() -> fx(() -> reopened.lookup(blink + "-slider") instanceof Slider s && s.getValue() == 47));
            fx(() -> { h.window().openPreferences(); return null; });
            var preferences = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> "Ticks por mudança".equals(reopened.lookup(blink + "-slider").getAccessibleText())));
            fx(() -> {
                var input = (TextField) reopened.lookup(blink);
                assertEquals("47", input.getText());
                assertEquals("Tempo entre mudanças", input.getTooltip().getText());
                h.window().openPreferences();
                return null;
            });
            var englishPreferences = settings();
            fx(() -> { ((ComboBox<StudioLanguage>) englishPreferences.getScene().lookup("#language-select")).setValue(StudioLanguage.ENGLISH); return null; });
            fire(englishPreferences, "settings-apply");
            await(() -> fx(() -> "Ticks per change".equals(reopened.lookup(blink + "-slider").getAccessibleText())));
            fx(() -> {
                var input = (TextField) reopened.lookup(blink);
                assertEquals("47", input.getText());
                assertEquals("Time between changes", input.getTooltip().getText());
                return null;
            });
            var split = selectArenas(h.stage());
            fx(() -> { split.setDividerPositions(.52, .72); reopened.setVvalue(1); return null; });
            capture(h.stage(), "arena-configurable-fields");
        }
    }

    @Test void authorsGameObjectsAndRestoresPanelWidthsByProject() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first = catalog.createProject(new ProjectCreationRequest("Workshop", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var second = catalog.createProject(new ProjectCreationRequest("Other project", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, first);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> "No Scenes in this project".equals(tree.getRoot().getChildren().getFirst().getValue())));
            assertArrayEquals(new double[]{.70, .85}, fx(split::getDividerPositions), .012);
            createInHierarchy(split, "newArena", "Arena A");
            await(() -> fx(() -> selectedName(tree, "Arena A")));
            await(() -> fx(() -> !tree.getRoot().getChildren().getFirst().getChildren().isEmpty()
                    && "Arena".equals(tree.getRoot().getChildren().getFirst().getChildren().getFirst().getValue())));
            fx(() -> { tree.getSelectionModel().select(tree.getRoot().getChildren().getFirst().getChildren().getFirst()); return null; });
            createInHierarchy(split, "newObject", "Room");
            await(() -> fx(() -> selectedName(tree, "Room")));
            fx(() -> {tree.getSelectionModel().select(tree.getRoot().getChildren().getFirst().getChildren().getFirst()); return null;});
            createInHierarchy(split, "newObject", "Robot");
            await(() -> fx(() -> selectedName(tree, "Robot")));
            String robotId = fx(() -> ((Button) split.lookup("#inspected-copy-id")).getTooltip().getText());
            hierarchyCommand(split, "moveUp");
            await(() -> fx(() -> "Robot".equals(tree.getRoot().getChildren().getFirst().getChildren().getFirst().getChildren().getFirst().getValue())));
            foreground(h.stage());
            fx(() -> {
                tree.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> System.out.println("NATIVE PRESS " + event.getTarget()));
                tree.addEventFilter(MouseEvent.DRAG_DETECTED, event -> System.out.println("NATIVE DRAG " + event.getTarget()));
                tree.addEventFilter(DragEvent.DRAG_DROPPED, event -> System.out.println("NATIVE DROP " + event.getTarget()));
                tree.applyCss(); tree.layout();
                return null;
            });
            var nativeStart = cellCenter(tree, "Robot");
            var nativeEnd = cellCenter(tree, "Room");
            System.out.println("NATIVE COORDINATES " + nativeStart + " -> " + nativeEnd);
            StudioDesktopRobotSupport.dragDivider(nativeStart, nativeEnd);
            System.out.println("NATIVE POINTER " + fx(() -> new javafx.scene.robot.Robot().getMousePosition()));
            await(() -> fx(() -> selectedName(tree, "Robot") && "Room".equals(tree.getSelectionModel().getSelectedItem().getParent().getValue())));
            exercisePositionEditor(split);
            capture(h.stage(), "arena-position-editor");
            fx(() -> {
                assertEquals(robotId, ((Button) split.lookup("#inspected-copy-id")).getTooltip().getText());
                ((TextField) split.lookup("#inspected-name")).setText("Repair robot");
                ((TextField) split.lookup("#transform-rotation")).setText("45");
                ((TextField) split.lookup("#transform-scale-y")).setText("2");
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> fx(() -> selectedName(tree, "Repair robot")));
            var dividerStart = fx(() -> {
                var divider = split.lookupAll(".split-pane-divider").stream()
                        .min(Comparator.comparingDouble(Node::getLayoutX)).orElseThrow();
                var bounds = divider.getBoundsInLocal();
                return divider.localToScreen(bounds.getCenterX(), bounds.getCenterY());
            });
            StudioDesktopRobotSupport.dragDivider(dividerStart, dividerStart.subtract(100, 0));
            var positions = fx(split::getDividerPositions);
            assertTrue(positions[0] < .65);
            var store = new ProjectLocalStudioStateStore(mapper);
            await(() -> Math.abs(store.load(first).arenaLayout().firstDivider() - positions[0]) < .012);
            closeProject(h);
            open(h, second);
            var other = selectArenas(h.stage());
            await(() -> fx(() -> other.getWidth() > 0));
            assertArrayEquals(new double[]{.70, .85}, fx(other::getDividerPositions), .012);
            closeProject(h);
            open(h, first);
            var reopened = selectArenas(h.stage());
            await(() -> fx(() -> reopened.getWidth() > 0));
            assertArrayEquals(positions, fx(reopened::getDividerPositions), .012);
            var saved = ProjectSceneFiles.list(first.rootPath()).getFirst().load().getFirst();
            assertEquals("Room", saved.name());
            var robot = saved.children().getFirst();
            assertEquals(robotId, robot.id());
            assertEquals("Repair robot", robot.name());
            assertEquals(new EditorScene.Transform(13, -4, 45, 1, 2), robot.transform());
            var reopenedTree = fx(() -> (TreeView<String>) reopened.lookup("#arena-hierarchy"));
            fx(() -> {
                var sceneRow = reopenedTree.getRoot().getChildren().getFirst();
                sceneRow.setExpanded(true);
                sceneRow.getChildren().getFirst().setExpanded(true);
                return null;
            });
            await(() -> fx(() -> !reopenedTree.getRoot().getChildren().getFirst().getChildren().getFirst().getChildren().isEmpty()));
            fx(() -> { reopenedTree.getRoot().getChildren().getFirst().getChildren().getFirst().getChildren().getFirst().setExpanded(true); return null; });
            foreground(h.stage());
            StudioDesktopRobotSupport.dragDivider(cellCenter(reopenedTree, "Repair robot"), cellCenter(reopenedTree, "Arena"));
            await(() -> fx(() -> selectedName(reopenedTree, "Repair robot")
                    && "Arena".equals(reopenedTree.getSelectionModel().getSelectedItem().getParent().getValue())));
            closeProject(h);
            open(h, first);
            selectArenas(h.stage());
            var roots = ProjectSceneFiles.list(first.rootPath()).getFirst().load();
            assertEquals(List.of("Room", "Repair robot"), roots.stream().map(EditorScene.GameObject::name).toList());
            assertTrue(roots.getFirst().children().isEmpty());
            assertEquals(robotId, roots.getLast().id());
            assertEquals(new EditorScene.Transform(13, -4, 45, 1, 2), roots.getLast().transform());
        }
    }

    private static void exercisePositionEditor(SplitPane split) throws Exception {
        var dragStart = fx(() -> {
            var x = (TextField) split.lookup("#transform-x");
            var plus = (Button) split.lookup("#transform-x-increase");
            var minus = (Button) split.lookup("#transform-x-decrease");
            var apply = (Button) split.lookup("#inspector-apply");
            var top = plus.localToScene(plus.getBoundsInLocal());
            var bottom = minus.localToScene(minus.getBoundsInLocal());
            assertTrue(top.getHeight() > 0 && top.getMaxY() <= bottom.getMinY() + 1);
            if (plus.getParent().isVisible()) assertTrue(top.getMaxX() <= x.localToScene(x.getBoundsInLocal()).getMinX());
            x.setText("12.5");
            assertTrue(apply.isDisabled());
            x.setText(Integer.toString(Integer.MAX_VALUE));
            assertTrue(plus.isDisabled());
            x.setText(Integer.toString(Integer.MIN_VALUE));
            assertTrue(minus.isDisabled());
            x.setText("12");
            minus.fire();
            assertEquals("11", x.getText());
            plus.fire();
            x.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DOWN, false, false, false, false));
            assertEquals("11", x.getText());
            x.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.UP, false, false, false, false));
            plus.fire();
            assertEquals("13", x.getText());
            var axis = split.lookup("#transform-y-axis");
            var bounds = axis.getBoundsInLocal();
            return axis.localToScreen(bounds.getCenterX(), bounds.getCenterY());
        });
        StudioDesktopRobotSupport.dragDivider(dragStart, dragStart.subtract(18, 0));
        assertEquals("-4", fx(() -> ((TextField) split.lookup("#transform-y")).getText()));
    }

    @Test void pongScenePreservesPrefabOverrideAcrossUnloadAndReopen() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = copyPongForConsultation(catalog);
        var copy = project.rootPath();
        ProjectSceneFiles.create(copy, "Secondary");
        ScenePlayCompositionFiles.save(copy, new p.studio.api.project.ScenePlayComposition(List.of(
                new p.studio.api.project.ScenePlayComposition.Row("Pong", false),
                new p.studio.api.project.ScenePlayComposition.Row("Secondary", true))));
        var scenePath = copy.resolve("scenes/Pong.json");
        var original = mapper.readTree(scenePath.toFile());
        var play = mapper.readTree(copy.resolve("scenes/.play.json").toFile());
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> tree.getRoot().getChildren().size() == 2));
            var row = fx(() -> tree.getRoot().getChildren().stream().filter(n -> "Pong".equals(n.getValue())).findFirst().orElseThrow());
            fx(() -> { tree.getSelectionModel().select(row); return null; });
            hierarchyCommand(split, "load");
            await(() -> fx(() -> !row.getChildren().isEmpty()));
            var inspector = selectArenaObject(h.stage(), "Pong", "CPU paddle");
            String field = "#behaviour-PaddleActor-side";
            await(() -> fx(() -> inspector.lookup(field) instanceof TextField));
            fx(() -> {
                var input = (TextField) inspector.lookup(field);
                input.setText("0");
                input.fireEvent(new javafx.event.ActionEvent());
                return null;
            });
            await(() -> mapper.readTree(scenePath.toFile()).at("/gameObjects/2/fieldOverrides/paddle/PaddleActor/side").asInt(-1) == 0);
            var expected = original.deepCopy();
            ((com.fasterxml.jackson.databind.node.ObjectNode) expected.at("/gameObjects/2/fieldOverrides/paddle/PaddleActor")).put("side", 0);
            assertEquals(expected, mapper.readTree(scenePath.toFile()));
            closeProject(h);
            open(h, project);
            var reopened = selectArenas(h.stage());
            var nextTree = fx(() -> (TreeView<String>) reopened.lookup("#arena-hierarchy"));
            await(() -> fx(() -> nextTree.getRoot().getChildren().size() == 2));
            fx(() -> {
                nextTree.getSelectionModel().select(nextTree.getRoot().getChildren().stream()
                        .filter(n -> "Pong".equals(n.getValue())).findFirst().orElseThrow());
                return null;
            });
            hierarchyCommand(reopened, "unload");
            await(() -> mapper.readTree(copy.resolve("scenes/.play.json").toFile()).equals(play));
            assertEquals(expected, mapper.readTree(scenePath.toFile()));
        }
    }

    @Test void scenePlayOrdersLoadedRowsAndPreservesManualEntryAcrossReopen() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Play", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var titleArena = ProjectSceneFiles.create(project.rootPath(), "Apresentação");
        titleArena.add(null, "prompt", "Start prompt");
        titleArena.add(null, "long", "Navigation instructions for the second controller");
        var oficina = ProjectSceneFiles.create(project.rootPath(), "Oficina");
        oficina.add(null, "bench", "Workbench");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> tree.getRoot().getChildren().size() == 2));
            fx(() -> { tree.getSelectionModel().select(tree.getRoot().getChildren().getLast()); return null; });
            await(() -> fx(() -> split.lookup("#arena-entry-mode") instanceof ComboBox<?>));
            await(() -> fx(() -> alignedArenaMarker(tree, "loadedAuto")));
            fx(() -> { ((ComboBox<?>) split.lookup("#arena-entry-mode")).getSelectionModel().select(1); return null; });
            await(() -> !oficina.autoEnter() && fx(() -> !tree.isDisabled()));
            await(() -> fx(() -> alignedArenaMarker(tree, "loadedManual")));
            hierarchyCommand(split, "moveUp");
            await(() -> fx(() -> tree.getRoot().getChildren().getFirst().getValue().equals("Oficina")
                    && split.lookup("#arena-entry-mode") != null && split.lookup("#arena-entry-mode").isDisabled()));
            assertFalse(oficina.autoEnter());
            hierarchyCommand(split, "unload");
            await(() -> fx(() -> !tree.isDisabled() && split.lookup("#arena-entry-mode") != null
                    && !split.lookup("#arena-entry-mode").isDisabled()));
            fx(() -> { tree.getSelectionModel().select(tree.getRoot().getChildren().getLast()); return null; });
            await(() -> fx(() -> split.lookup("#arena-entry-mode") != null && split.lookup("#arena-entry-mode").isDisabled()));
            fx(() -> {
                split.setDividerPositions(.58, .82);
                tree.getRoot().getChildren().getLast().setExpanded(true);
                return null;
            });
            await(() -> fx(() -> tree.lookup(".arena-icon-object") != null));
            var popup = fx(() -> {
                var cell = (TreeCell<?>) tree.lookup(".tree-cell:selected");
                assertEquals("Apresentação", cell.getText());
                Node star = cell.lookup(".arena-icon-loadedInitial");
                assertNotNull(star);
                double right = tree.localToScene(tree.getLayoutBounds()).getMaxX();
                double gap = right - star.localToScene(star.getBoundsInLocal()).getMaxX();
                assertTrue(gap >= 0 && gap < 18, "Trailing star gap " + gap);
                var horizontal = tree.lookupAll(".scroll-bar").stream().map(ScrollBar.class::cast)
                        .filter(bar -> bar.isVisible() && bar.getOrientation() == javafx.geometry.Orientation.HORIZONTAL)
                        .findFirst().orElseThrow();
                horizontal.setValue(horizontal.getMax());
                assertEquals(right - gap, star.localToScene(star.getBoundsInLocal()).getMaxX(), 1);
                horizontal.setValue(0);
                assertTrue(cell.getAccessibleText().contains("Loaded · Initial · Auto"));
                assertEquals(cell.getAccessibleText(), cell.getTooltip().getText());
                assertNotNull(tree.lookup(".arena-icon-unloaded"));
                var menu = openContextMenu(cell);
                menu.getScene().getRoot().applyCss();
                for (var item : menu.getItems()) {
                    if (item instanceof SeparatorMenuItem) continue;
                    assertNotNull(item.getGraphic(), item.getText());
                    assertTrue(item.getGraphic().getBoundsInLocal().getWidth() > 0, item.getText());
                }
                var label = (Label) menu.getScene().lookup("#arena-newArena .label");
                var objectCell = tree.lookup(".arena-icon-object").getParent();
                assertTrue(label.getFont().getSize() > ((TreeCell<?>) objectCell).getFont().getSize());
                var moveIcon = (javafx.scene.layout.Region) menu.getScene().lookup(".arena-icon-moveUp");
                var moveLabel = (Label) menu.getScene().lookup("#arena-moveUp .label");
                assertEquals(moveLabel.getTextFill(), moveIcon.getBackground().getFills().getFirst().getFill());
                return menu;
            });
            capture(popup, "arena-hierarchy-menu");
            var propertyMenu = fx(() -> {
                var menuFont = ((Label) popup.getScene().lookup("#arena-newArena .label")).getFont().getSize();
                popup.hide();
                var objectCell = (TreeCell<?>) tree.lookup(".arena-icon-object").getParent();
                var objectMenu = openContextMenu(objectCell);
                assertEquals(menuFont, ((Label) objectMenu.getScene().lookup("#arena-newArena .label")).getFont().getSize(), .01);
                objectMenu.hide();
                var copyId = (Button) split.lookup("#inspected-copy-id");
                assertNotNull(copyId.getTooltip().getText());
                copyId.fire();
                assertEquals(copyId.getTooltip().getText(), javafx.scene.input.Clipboard.getSystemClipboard().getString());
                var field = (TextField) split.lookup("#inspected-name");
                field.selectAll();
                var editMenu = openContextMenu(field);
                for (var item : editMenu.getItems()) {
                    if (item instanceof SeparatorMenuItem) continue;
                    assertEquals(menuFont, ((Label) editMenu.getScene().lookup("#" + item.getId() + " .label")).getFont().getSize(), .01);
                    assertNotNull(((javafx.scene.layout.Region) item.getGraphic()).getShape(), item.getText());
                }
                assertFalse(editMenu.getItems().stream().filter(i -> "arena-copy".equals(i.getId())).findFirst().orElseThrow().isDisable());
                return editMenu;
            });
            capture(propertyMenu, "arena-inspector-property-menu");
            fx(() -> {
                propertyMenu.hide();
                tree.getSelectionModel().select(tree.getRoot().getChildren().getLast());
                return null;
            });
            capture(h.stage(), "arena-hierarchy-states");
            var saved = ScenePlayCompositionFiles.read(project.rootPath());
            assertEquals(List.of("Oficina", "Apresentação"), saved.scenes().stream().map(r -> r.name()).toList());
            assertEquals(Map.of("Oficina", false, "Apresentação", true), saved.selection());
            closeProject(h);
            open(h, project);
            var reopened = selectArenas(h.stage());
            var again = fx(() -> (TreeView<String>) reopened.lookup("#arena-hierarchy"));
            await(() -> fx(() -> again.getRoot().getChildren().size() == 2));
            assertEquals(List.of("Oficina", "Apresentação"),
                    fx(() -> again.getRoot().getChildren().stream().map(TreeItem::getValue).toList()));
            foreground(h.stage());
            var point = cellCenter(again, "Oficina");
            fx(() -> {
                var mouse = new javafx.scene.robot.Robot();
                mouse.mouseMove(point);
                mouse.mouseClick(MouseButton.PRIMARY);
                mouse.mouseClick(MouseButton.PRIMARY);
                return null;
            });
            await(() -> fx(() -> {
                var row = again.getRoot().getChildren().getFirst();
                return selectedName(again, "Oficina") && row.isExpanded()
                        && row.getChildren().stream().anyMatch(child -> "Workbench".equals(child.getValue()));
            }));
            assertEquals(List.of(new ScenePlayComposition.Row("Oficina", true), new ScenePlayComposition.Row("Apresentação", true)),
                    ScenePlayCompositionFiles.read(project.rootPath()).scenes());
            assertFalse(oficina.autoEnter());
            hierarchyCommand(reopened, "removeFromPlay");
            await(() -> fx(() -> again.getRoot().getChildren().size() == 1));
            assertTrue(Files.isRegularFile(project.rootPath().resolve("scenes/Oficina.json")));
            fx(() -> { h.window().openPreferences(); return null; });
            var preferences = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select")).setValue(StudioLanguage.PORTUGUESE);
                ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select")).setValue(Theme.LIGHT);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> !preferences.isShowing()));
            var headerPopup = fx(() -> {
                again.getSelectionModel().select(again.getRoot().getChildren().getFirst());
                assertTrue(((TreeCell<?>) again.lookup(".tree-cell:selected")).getAccessibleText().contains("Carregada · Inicial · Auto"));
                var menu = (MenuButton) reopened.lookup("#arena-commands");
                menu.show();
                for (String id : List.of("arena-unload", "arena-removeFromPlay"))
                    assertTrue(menu.getItems().stream().filter(item -> id.equals(item.getId())).findFirst().orElseThrow().isDisable());
                var add = menu.getItems().stream().filter(Menu.class::isInstance).map(Menu.class::cast).findFirst().orElseThrow();
                assertNotNull(add.getItems().getFirst().getGraphic());
                return add.getParentPopup();
            });
            capture(headerPopup, "arena-hierarchy-menu-light");
            fx(() -> { headerPopup.hide(); return null; });
        }
    }

    private static boolean alignedArenaMarker(TreeView<?> tree, String state) {
        var marker = tree.lookup(".arena-icon-" + state);
        var star = tree.lookup(".arena-icon-loadedInitial");
        if (marker == null || star == null) return false;
        double x = marker.localToScene(marker.getBoundsInLocal()).getMaxX();
        double gap = tree.localToScene(tree.getLayoutBounds()).getMaxX() - x;
        return gap >= 0 && gap < 18 && Math.abs(star.localToScene(star.getBoundsInLocal()).getMaxX() - x) <= 1;
    }


    @Test void prefabCatalogueCreatesSearchesAndDeletesWithoutAnArena() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Lights", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var otherProject = catalog.createProject(new ProjectCreationRequest("Other Lights", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var store = new ProjectLocalStudioStateStore(mapper);
        var arenaLayout = new ProjectLocalStudioState.ArenaLayout(.58, .80);
        store.save(project, ProjectLocalStudioState.defaults().withArenaLayout(arenaLayout));
        var library = new ProjectPrefabFiles(project.rootPath());
        library.create("Lamp");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var area = selectPrefabs(h.stage());
            var list = fx(() -> (ListView<EditorScene.Prefab>) area.lookup("#prefab-list"));
            var tree = fx(() -> (TreeView<EditorScene.GameObject>) area.lookup("#prefab-source-tree"));
            var search = fx(() -> (TextField) area.lookup("#prefab-search"));
            await(() -> fx(() -> tree.getRoot() != null && "Lamp".equals(tree.getRoot().getValue().name())));
            assertArrayEquals(new double[]{.70, .85}, fx(area::getDividerPositions), .012);
            fx(() -> { ((Button) area.lookup("#prefab-create")).fire(); return null; });
            var dialog = chatDialog("prefab-create-dialog");
            fx(() -> {
                ((TextField) dialog.getScene().lookup("#prefab-new-name")).setText("Beacon");
                ((Button) ((DialogPane) dialog.getScene().getRoot()).lookupButton(ButtonType.OK)).fire();
                return null;
            });
            await(() -> fx(() -> list.getItems().size() == 2 && tree.getRoot() != null && tree.getRoot().getValue().name().equals("Beacon")));
            fx(() -> {
                search.setText("aMp");
                assertEquals(List.of("Lamp"), list.getItems().stream().map(EditorScene.Prefab::name).toList());
                assertNull(list.getSelectionModel().getSelectedItem());
                assertEquals("Beacon", tree.getRoot().getValue().name());
                list.getSelectionModel().selectFirst();
                return null;
            });
            await(() -> fx(() -> tree.getRoot() != null && tree.getRoot().getValue().name().equals("Lamp")));
            fx(() -> { search.clear(); ((Button) area.lookup("#prefab-remove")).fire(); return null; });
            var confirm = chatDialog("prefab-delete-dialog");
            fx(() -> { ((Button)((DialogPane)confirm.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            await(() -> fx(() -> list.getItems().size() == 1 && tree.getRoot() != null && tree.getRoot().getValue().name().equals("Beacon")));
            assertEquals(List.of("Beacon"), library.list().stream().map(EditorScene.Prefab::name).toList());
            assertTrue(ProjectSceneFiles.list(project.rootPath()).isEmpty());
            foreground(h.stage());
            capture(h.stage(), "prefabs-default-widths");
            var dividerStart = fx(() -> {
                var divider = area.lookupAll(".split-pane-divider").stream()
                        .filter(node -> node.getParent() == area)
                        .max(Comparator.comparingDouble(Node::getLayoutX)).orElseThrow();
                var bounds = divider.getBoundsInLocal();
                return divider.localToScreen(bounds.getCenterX(), bounds.getCenterY());
            });
            StudioDesktopRobotSupport.dragDivider(dividerStart, dividerStart.subtract(55, 0));
            var positions = fx(area::getDividerPositions);
            assertTrue(positions[1] < .83);
            await(() -> Math.abs(store.load(project).prefabLayout().secondDivider() - positions[1]) < .012);
            assertEquals(arenaLayout, store.load(project).arenaLayout());
            closeProject(h);
            open(h, otherProject);
            var other = selectPrefabs(h.stage());
            await(() -> fx(() -> other.getWidth() > 0));
            assertArrayEquals(new double[]{.70, .85}, fx(other::getDividerPositions), .012);
            closeProject(h);
            open(h, project);
            var reopened = selectPrefabs(h.stage());
            await(() -> fx(() -> reopened.getWidth() > 0));
            assertArrayEquals(positions, fx(reopened::getDividerPositions), .012);
        }
    }

    private static SplitPane selectPrefabs(Stage stage) throws Exception {
        return fx(() -> {
            var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
            var tab = tabs.getTabs().stream().filter(t -> "prefabs-tab".equals(t.getId())).findFirst().orElseThrow();
            tabs.getSelectionModel().select(tab);
            return (SplitPane) tab.getContent();
        });
    }

    @Test void hierarchyExtractsInstantiatesAndOpensTheSharedPrefabSource() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Lights", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        writeInspectorProbes(project.rootPath());
        var board = ProjectSceneFiles.create(project.rootPath(), "Board");
        board.add(null, "left", "Left Lamp");
        board.add("left", "lens", "Lens");
        new ProjectPrefabFiles(project.rootPath()).create("Spare");
        board.attach("left", "BlinkLight");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var inspector = selectArenaObject(h.stage(), "Board", "Left Lamp");
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            fx(() -> { split.setDividerPositions(.48, .70); return null; });
            createInHierarchy(split, "createPrefab", "Lamp");
            await(() -> fx(() -> inspector.lookup("#open-prefab") instanceof Button b && b.isVisible()
                    && "Lamp".equals(((Label) inspector.lookup("#inspected-prefab")).getText())));
            assertNotNull(fx(() -> inspector.lookup("#remove-behaviour-BlinkLight")));
            assertEquals("left", board.load().getFirst().id());
            fx(() -> { tree.getSelectionModel().select(tree.getRoot().getChildren().getFirst().getChildren().getFirst()); return null; });
            hierarchyCommand(split, "instantiatePrefab");
            await(() -> fx(() -> Window.getWindows().stream().anyMatch(w -> w.isShowing() && w.getScene().lookup("#instantiate-prefab-dialog") != null)));
            var choice = chatDialog("instantiate-prefab-dialog");
            fx(() -> { ((Button) ((DialogPane) choice.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            await(() -> fx(() -> selectedName(tree, "Lamp") && tree.lookupAll(".arena-icon-prefab").size() >= 2));
            fx(() -> { ((Button) inspector.lookup("#open-prefab")).fire(); return null; });
            var editor = openPrefabWorkspace(h.stage());
            String fieldId = "#behaviour-BlinkLight-halfPeriodTicks";
            await(() -> fx(() -> editor.lookup(fieldId) instanceof TextField));
            fx(() -> {
                var input = (TextField) editor.lookup(fieldId);
                assertFalse(input.isDisabled());
                assertNotNull(editor.lookup("#remove-behaviour-BlinkLight"));
                input.setText("17");
                ((Button) editor.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> fx(() -> inspector.lookup(fieldId) instanceof TextField field && "17".equals(field.getText())));
            assertSame(editor, openPrefabWorkspace(h.stage()));
            selectArenas(h.stage());
            var period = new EditorScene.PropertyKey("BlinkLight", "halfPeriodTicks");
            for (var object : board.load()) assertEquals(17, object.properties().get(period).value());
            fx(() -> {
                var input = (TextField) inspector.lookup(fieldId);
                var reset = (Button) inspector.lookup(fieldId + "-reset");
                assertTrue(reset.isDisabled());
                input.setText("100");
                assertTrue(inspector.lookup("#inspector-apply").isDisabled());
                assertFalse(reset.isDisabled());
                assertEquals("Restore value from Lamp (17)", reset.getTooltip().getText());
                reset.fire();
                assertEquals("17", input.getText());
                assertTrue(reset.isDisabled());
                assertFalse(inspector.lookup("#inspector-apply").isVisible());
                ((Slider) inspector.lookup(fieldId + "-slider")).setValue(20);
                input.fireEvent(new javafx.event.ActionEvent());
                return null;
            });
            await(() -> board.load().getLast().properties().get(period).overridden() && fx(() -> !inspector.isDisabled()));
            assertEquals(17, board.load().getFirst().properties().get(period).value());
            assertEquals(20, board.load().getLast().properties().get(period).value());
            capture(h.stage(), "arena-prefab-instances");
            closeProject(h);
            open(h, project);
            var reopened = selectArenaObject(h.stage(), "Board", "Lamp");
            await(() -> fx(() -> reopened.lookup(fieldId) instanceof TextField field && "20".equals(field.getText())));
            fx(() -> {
                ((Button) reopened.lookup(fieldId + "-reset")).fire();
                assertEquals("17", ((TextField) reopened.lookup(fieldId)).getText());
                ((Button) reopened.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> !board.load().getLast().properties().get(period).overridden());
            await(() -> fx(() -> reopened.lookup(fieldId) instanceof TextField field && "17".equals(field.getText())));
            fx(() -> { ((Button) reopened.lookup("#remove-behaviour-BlinkLight")).fire(); return null; });
            var removal = chatDialog("arena-remove-behaviour-dialog");
            fx(() -> { ((Button) ((DialogPane) removal.getScene().getRoot()).lookupButton(ButtonType.OK)).fire(); return null; });
            await(() -> fx(() -> reopened.lookup(".arena-behaviour-removed") != null && reopened.lookup(fieldId) == null));
            assertEquals(List.of("BlinkLight"), fx(() -> behaviourNames(reopened)));
            assertNull(fx(() -> reopened.lookup("#remove-behaviour-BlinkLight")));
            capture(h.stage(), "arena-prefab-removed-behaviour");
            closeProject(h);
            open(h, project);
            var hidden = selectArenaObject(h.stage(), "Board", "Lamp");
            await(() -> fx(() -> hidden.lookup("#restore-behaviour-BlinkLight") instanceof Button));
            fx(() -> { ((Button) hidden.lookup("#restore-behaviour-BlinkLight")).fire(); return null; });
            await(() -> fx(() -> hidden.lookup(fieldId) instanceof TextField field && "17".equals(field.getText())
                    && hidden.lookup("#remove-behaviour-BlinkLight") != null));

            addOnlyAvailableBehaviour(hidden);
            await(() -> fx(() -> behaviourNames(hidden).equals(List.of("BlinkLight", "TitleMenu"))));
            assertEquals(List.of("BlinkLight"), board.load().getFirst().behaviours());
            fx(() -> { ((Button) hidden.lookup("#open-prefab")).fire(); return null; });
            var workspace = openPrefabWorkspace(h.stage());
            var sourceInspector = fx(() -> (ScrollPane) workspace.lookup("#game-object-inspector"));
            await(() -> fx(() -> sourceInspector.lookup(fieldId) != null));
            fx(() -> {
                assertEquals(3, workspace.getItems().size());
                assertEquals("prefab-work-area", workspace.getItems().getFirst().getId());
                assertTrue(workspace.getItems().getFirst().getBoundsInParent().getWidth() > 0);
                var column = (SplitPane) workspace.getItems().get(1);
                assertEquals(javafx.geometry.Orientation.VERTICAL, column.getOrientation());
                assertNotNull(column.getItems().getFirst().lookup("#prefab-source-tree"));
                assertEquals("prefab-catalogue", column.getItems().getLast().getId());
                return null;
            });
            addOnlyAvailableBehaviour(sourceInspector);
            await(() -> fx(() -> behaviourNames(sourceInspector).equals(List.of("BlinkLight", "TitleMenu"))));
            fx(() -> { sourceInspector.setVvalue(1); return null; });
            capture(h.stage(), "prefabs-tab");
            selectArenas(h.stage());
            await(() -> fx(() -> behaviourNames(hidden).equals(List.of("BlinkLight", "TitleMenu", "TitleMenu"))));
            fx(() -> {
                var local = hidden.lookup("#remove-local-behaviour-TitleMenu").getParent();
                assertTrue(local.getStyleClass().contains("arena-behaviour-removed"));
                assertFalse(hidden.lookup("#remove-behaviour-TitleMenu").getParent().getStyleClass().contains("arena-behaviour-removed"));
                hidden.setVvalue(1);
                return null;
            });
            var currentSplit = selectArenas(h.stage());
            fx(() -> { currentSplit.setDividerPositions(.46, .66); hidden.setVvalue(1); return null; });
            capture(h.stage(), "prefab-shadowed-behaviour");
            fx(() -> { ((Button) hidden.lookup("#open-prefab")).fire(); return null; });
            openPrefabWorkspace(h.stage());
            await(() -> fx(() -> sourceInspector.lookup("#remove-behaviour-TitleMenu") instanceof Button));
            for (var answer : List.of(ButtonType.CANCEL, ButtonType.OK)) {
                fx(() -> { ((Button) sourceInspector.lookup("#remove-behaviour-TitleMenu")).fire(); return null; });
                var confirm = chatDialog("arena-remove-behaviour-dialog");
                fx(() -> { ((Button) ((DialogPane) confirm.getScene().getRoot()).lookupButton(answer)).fire(); return null; });
                if (answer == ButtonType.CANCEL) assertTrue(board.load().getFirst().behaviours().contains("TitleMenu"));
            }
            await(() -> fx(() -> sourceInspector.lookup("#remove-behaviour-TitleMenu") == null));
            selectArenas(h.stage());
            await(() -> fx(() -> hidden.lookup("#remove-local-behaviour-TitleMenu") instanceof Button local
                    && !local.getParent().getStyleClass().contains("arena-behaviour-removed")));
            assertEquals(List.of("BlinkLight"), board.load().getFirst().behaviours());
            var arenaTree = fx(() -> (TreeView<String>) currentSplit.lookup("#arena-hierarchy"));
            fx(() -> {
                var lamp = arenaTree.getSelectionModel().getSelectedItem();
                lamp.setExpanded(true);
                arenaTree.getSelectionModel().select(lamp.getChildren().getFirst());
                ((Button) hidden.lookup("#open-prefab")).fire();
                return null;
            });
            openPrefabWorkspace(h.stage());
            await(() -> fx(() -> sourceInspector.lookup("#inspected-copy-id") instanceof Button id && "lens".equals(id.getTooltip().getText())));
            selectArenas(h.stage());
            assertTrue(fx(() -> selectedName(arenaTree, "Lens")));
        }
    }

    @Test void hierarchyDeletesSubtreesAndOnlyEmptyArenasAfterConfirmation() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Workshop", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        ProjectSceneFiles.create(project.rootPath(), "Spare");
        var stored = ProjectSceneFiles.create(project.rootPath(), "Arena A");
        stored.add(null, "room", "Room");
        stored.add("room", "robot", "Robot");
        stored.add("robot", "tool", "Tool");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new p.studio.core.project.preferences.JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> "Arena A".equals(tree.getRoot().getChildren().getFirst().getValue())));
            var arena = fx(() -> tree.getRoot().getChildren().getFirst());
            fx(() -> { tree.getSelectionModel().select(arena); return null; });
            await(() -> fx(() -> "Room".equals(gameplay(arena).getChildren().getFirst().getValue())));
            fx(() -> {
                var menu = (MenuButton) split.lookup("#arena-commands");
                menu.show();
                assertTrue(menu.getItems().stream().filter(i -> "arena-delete".equals(i.getId())).findFirst().orElseThrow().isDisable());
                menu.hide();
                arena.setExpanded(true);
                var room = gameplay(arena).getChildren().getFirst();
                room.setExpanded(true);
                tree.getSelectionModel().select(room.getChildren().getFirst());
                return null;
            });
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.CANCEL);
            assertEquals("tool", stored.load().getFirst().children().getFirst().children().getFirst().id());
            fx(() -> {
                tree.requestFocus();
                tree.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DELETE, false, false, false, false));
                return null;
            });
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> selectedName(tree, "Room")));
            assertTrue(stored.load().getFirst().children().isEmpty());
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> selectedName(tree, "Arena A")));
            assertTrue(stored.load().isEmpty());

            // Another author adds a root after the dialog opens.
            hierarchyCommand(split, "delete");
            stored.add(null, "late", "Late arrival");
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> "Late arrival".equals(gameplay(arena).getChildren().getFirst().getValue())));
            assertEquals("late", stored.load().getFirst().id());
            fx(() -> { tree.getSelectionModel().select(gameplay(arena).getChildren().getFirst()); return null; });
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> selectedName(tree, "Arena A")));
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.CANCEL);
            assertTrue(Files.exists(project.rootPath().resolve("scenes/Arena A.json")));
            hierarchyCommand(split, "delete");
            dismissHierarchyDelete(ButtonType.OK);
            await(() -> fx(() -> "Spare".equals(tree.getRoot().getChildren().getFirst().getValue())));
            assertNull(fx(() -> ((ScrollPane) split.lookup("#game-object-inspector")).getContent()));
            closeProject(h);
            open(h, project);
            var reopened = selectArenas(h.stage());
            var reopenedTree = fx(() -> (TreeView<?>) reopened.lookup("#arena-hierarchy"));
            await(() -> fx(() -> "Spare".equals(reopenedTree.getRoot().getChildren().getFirst().getValue())));
        }
    }

    private static void dismissHierarchyDelete(ButtonType choice) throws Exception {
        var stage = chatDialog("arena-delete-dialog");
        fx(() -> {
            var pane = (DialogPane) stage.getScene().getRoot();
            ((Button) pane.lookupButton(choice)).fire();
            return null;
        });
    }

    private static boolean selectedName(TreeView<String> tree, String name) {
        var selected = tree.getSelectionModel().getSelectedItem();
        return !tree.isDisabled() && selected != null && name.equals(selected.getValue());
    }

    private static javafx.geometry.Point2D cellCenter(TreeView<String> tree, String name) throws Exception {
        var point = new AtomicReference<javafx.geometry.Point2D>();
        await(() -> fx(() -> {
            for (var node : tree.lookupAll(".tree-cell")) {
                if (!(node instanceof TreeCell<?> cell) || cell.isEmpty() || !cell.isVisible()
                        || !name.equals(cell.getText())) {
                    continue;
                }
                var bounds = cell.getBoundsInLocal();
                if (bounds.getWidth() > 0 && bounds.getHeight() > 0) {
                    var center = cell.localToScreen(bounds.getCenterX(), bounds.getCenterY());
                    if (center != null) {
                        point.set(center);
                        return true;
                    }
                }
            }
            return false;
        }));
        return point.get();
    }

    private static void hierarchyCommand(SplitPane split, String command) throws Exception {
        fx(() -> {
            var menu = (MenuButton) split.lookup("#arena-commands");
            menu.show();
            var item = menu.getItems().stream().filter(i -> ("arena-" + command).equals(i.getId())).findFirst().orElseThrow();
            assertFalse(item.isDisable(), "Hierarchy command disabled: " + command);
            menu.hide();
            item.fire();
            return null;
        });
    }

    private static void createInHierarchy(SplitPane split, String command, String name) throws Exception {
        hierarchyCommand(split, command);
        var dialog = chatDialog("arena-new-name");
        fx(() -> {
            ((TextField) dialog.getScene().lookup("#arena-new-name")).setText(name);
            ((Button) ((DialogPane) dialog.getScene().getRoot()).lookupButton(ButtonType.OK)).fire();
            return null;
        });
    }

    @Test void arenasLoadIndependentlyAndInspectOneGameObject() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project = catalog.createProject(new ProjectCreationRequest("Arena fixture", catalog.projectsRoot(),
                "pbs", 1, ProjectTarget.Game, "src", 2, null));
        var directory = Files.createDirectory(project.rootPath().resolve("scenes"));
        Files.writeString(directory.resolve("Empty Arena.json"), "{\"gameObjects\":[]}");
        var fixture = directory.resolve("Test Arena.json");
        Files.writeString(fixture, "{}");
        var windows = new p.studio.core.project.preferences.JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        RuntimeSettingsStore runtimes = new RuntimeSettingsStore(){public String load(){return null;}public void save(String path){}};
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            var inspector = fx(() -> (ScrollPane) split.lookup("#game-object-inspector"));
            await(() -> fx(() -> tree.getRoot().getChildren().size() == 2));
            var empty = fx(() -> tree.getRoot().getChildren().getFirst());
            var arena = fx(() -> tree.getRoot().getChildren().getLast());
            fx(() -> {
                assertEquals("Empty Arena", empty.getValue());
                assertFalse(empty.isExpanded());
                assertEquals("Test Arena", arena.getValue());
                assertNull(inspector.getContent());
                empty.setExpanded(true);
                arena.setExpanded(true);
                return null;
            });
            await(() -> fx(() -> "Arena".equals(empty.getChildren().getFirst().getValue()) && empty.getChildren().getFirst().getChildren().isEmpty()
                    && gameplay(arena).getChildren().getFirst().getValue().startsWith("Could not load")));
            String longName = "A long object name ".repeat(90).strip();
            var document = mapper.createObjectNode();
            var parent = document.putArray("gameObjects").addObject().put("id", "sensor-rig").put("name", "Sensor rig");
            parent.putArray("behaviours").add("Scanner").add("Diagnostics");
            var children = parent.putArray("children");
            children.addObject().put("id", "left").put("name", "Left sensor");
            var readings = children.addObject().put("id", "right").put("name", "Right sensor").putArray("children");
            var manyBehaviours = readings.addObject().put("id", "selected").put("name", longName).putArray("behaviours");
            for (int i = 0; i < 48; i++) manyBehaviours.add("Module" + i);
            for (int i = 0; i < 100; i++) readings.addObject().put("id", "reading-" + i).put("name", "Reading " + i);
            mapper.writeValue(fixture.toFile(), document);
            fx(() -> {arena.setExpanded(false); arena.setExpanded(true); return null;});
            await(() -> fx(() -> "Sensor rig".equals(gameplay(arena).getChildren().getFirst().getValue())));
            fx(() -> {
                var rootObject = gameplay(arena).getChildren().getFirst();
                rootObject.setExpanded(true);
                tree.getSelectionModel().select(rootObject);
                assertEquals("sensor-rig", ((Button) inspector.getContent().lookup("#inspected-copy-id")).getTooltip().getText());
                assertEquals(List.of("Scanner", "Diagnostics"), behaviourNames(inspector));
                var rightSensor = rootObject.getChildren().getLast();
                rightSensor.setExpanded(true);
                tree.getSelectionModel().select(rightSensor.getChildren().getFirst());
                assertEquals(1, tree.getSelectionModel().getSelectedItems().size());
                assertEquals("selected", ((Button) inspector.getContent().lookup("#inspected-copy-id")).getTooltip().getText());
                assertEquals(48, behaviourNames(inspector).size());
                assertEquals(longName, ((TextField) inspector.getContent().lookup("#inspected-name")).getText());
                return null;
            });
            foreground(h.stage());
            for (int index = 0; index < 2; index++) {
                int divider = index;
                var start = fx(() -> {
                    var node = split.lookupAll(".split-pane-divider").stream()
                            .sorted(Comparator.comparingDouble(Node::getLayoutX)).toList().get(divider);
                    var bounds = node.getBoundsInLocal();
                    return node.localToScreen(bounds.getCenterX(), bounds.getCenterY());
                });
                double initial = fx(() -> split.getDividerPositions()[divider]);
                StudioDesktopRobotSupport.dragDivider(start, start.subtract(45, 0));
                assertTrue(fx(() -> split.getDividerPositions()[divider] < initial - .015));
            }
            await(() -> fx(() -> tree.lookupAll(".scroll-bar").stream().filter(Node::isVisible).count() == 2));
            assertTrue(fx(() -> inspector.lookupAll(".scroll-bar").stream().map(ScrollBar.class::cast)
                    .anyMatch(bar -> bar.isVisible() && bar.getOrientation() == javafx.geometry.Orientation.VERTICAL)));
            assertEquals(ScrollPane.ScrollBarPolicy.NEVER, fx(inspector::getHbarPolicy));
            capture(h.stage(), "arenas-scroll-overflow");
            fx(() -> {
                tree.getSelectionModel().select(empty);
                assertNotNull(((TitledPane) inspector.getContent()).getContent().lookup("#arena-entry-mode"));
                var rig = gameplay(arena).getChildren().getFirst();
                rig.getChildren().getLast().setExpanded(false);
                tree.getSelectionModel().select(rig);
                assertEquals("sensor-rig", ((Button) inspector.getContent().lookup("#inspected-copy-id")).getTooltip().getText());
                return null;
            });
            capture(h.stage(), "arenas-inspect-object");
            fx(() -> {
                tree.getSelectionModel().clearSelection();
                assertNull(inspector.getContent());
                return null;
            });
        }
    }

}
