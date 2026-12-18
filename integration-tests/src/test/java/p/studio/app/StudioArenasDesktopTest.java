package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.util.*;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import java.util.stream.StreamSupport;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Orientation;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.input.Clipboard;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.robot.Robot;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.packer.Packer;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.automation.AgentIntegrationPreparation;
import p.studio.api.automation.AutomationConnectionLifecycle;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.project.GameObjectDocument.BankOption;
import p.studio.api.session.*;
import p.studio.app.assets.AssetBudgetInspection;
import p.studio.app.assets.FileAssetBatchWorkspace;
import p.studio.app.compiler.CompilerProjectKnowledge;
import p.studio.app.lsp.InProcessLanguageWorkspace;
import p.studio.app.operation.ExecutorOperationExecutor;
import p.studio.core.assets.DefaultAssetAuthoringService;
import p.studio.core.project.*;
import p.studio.core.project.preferences.JsonRuntimeSettingsStore;
import p.studio.core.project.preferences.JsonWindowStateStore;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.window.*;

/** Arena, prefab and inspector behavior on real desktop stages. */
@Tag("integration")
class StudioArenasDesktopTest {
    @TempDir Path temporary;
    private final StudioDesktopWindowSupport support = new StudioDesktopWindowSupport();

    @BeforeAll
    static void start() throws Exception {
        startFx();
    }

    @AfterAll
    static void end() {
        endFx();
    }

    private static List<String> behaviourNames(ScrollPane inspector) {
        var list =
                (VBox)
                        inspector.getContent().lookupAll(".arena-section").stream()
                                .map(TitledPane.class::cast)
                                .map(TitledPane::getContent)
                                .filter(content -> "inspected-behaviours".equals(content.getId()))
                                .findFirst()
                                .orElseThrow();
        return list.getChildren().stream()
                .filter(n -> n instanceof HBox)
                .map(n -> ((Label) n.lookup(".label")).getText())
                .toList();
    }

    private static SplitPane selectArenas(Stage stage) throws Exception {
        return fx(() -> {
            var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
            var tab =
                    tabs.getTabs().stream()
                            .filter(t -> "arenas-tab".equals(t.getId()))
                            .findFirst()
                            .orElseThrow();
            tabs.getSelectionModel().select(tab);
            return (SplitPane) tab.getContent();
        });
    }

    @Test
    void spriteChooserSelectsVisualMembersAndCancelKeepsDraftUnchanged() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var windows = new JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var root = temporary.resolve("beacon-sprite-chooser");
        BeaconWorkshopFixture.extract(root, mapper);
        Files.writeString(
                root.resolve("src/game/vector_fixture.pbs"),
                """
                import { Vec2Def } from @core:math;
                [Behaviour(name="OffsetFixture")] rom OffsetFixtureDef {
                    [Field(label_en="Offset")] [Vec2] displacement: Vec2Def;
                }
                [BehaviourUI(name="OffsetUIFixture")] rom OffsetUIFixtureDef {
                    [Field(label_en="Offset")] [Vec2] displacement: Vec2Def;
                }
                """);
        var path = root.resolve("scenes/Beacon Workshop.json");
        var scene = (ObjectNode) mapper.readTree(path.toFile());
        var added = scene.withArray("gameObjects").addObject();
        added.put("id", "chooser-test").put("name", "Chooser test");
        added.putArray("behaviours").add("SpriteRenderer");
        added.withArray("behaviours").add("OffsetFixture");
        var legacySprite = added.putObject("behaviourProperties").putObject("SpriteRenderer");
        legacySprite
                .putObject("tile")
                .put("bank", "baec0001-2026-4000-8000-000000000004")
                .put("member", "floor");
        legacySprite
                .putObject("palette")
                .put("bank", "baec0001-2026-4000-8000-000000000004")
                .put("member", "original:workshop");
        var indicator = scene.withArray("ui").get(0).withArray("children").get(0);
        var vectorUI = ((ObjectNode) indicator).withArray("behaviours").addObject();
        vectorUI.put("id", "vector-ui-test").put("type", "OffsetUIFixture");
        vectorUI.putObject("properties");
        vectorUI.putObject("references");
        mapper.writeValue(path.toFile(), scene);
        var project = catalog.openProject(root);
        var access = new ProjectAccessRegistry();
        var knowledge = new CompilerProjectKnowledge(access, catalog, mapper);
        try (var packer = Packer.bootstrap(mapper, event -> {});
                var operations = Executors.newSingleThreadExecutor()) {
            var executor = new ExecutorOperationExecutor(operations);
            var workspace =
                    new FileAssetBatchWorkspace(
                            mapper,
                            packer.workspaceService(),
                            new AssetBudgetInspection(
                                            mapper, packer.workspaceService(), setups::load)
                                    ::inspect);
            var authoring = new DefaultAssetAuthoringService(access, catalog, workspace, executor);
            try (var backend =
                            new InProcessLanguageWorkspace(null, null, catalog, knowledge, mapper);
                    var sessions =
                            new StudioApplicationConfiguration()
                                    .projectSessionFactory(
                                            new ProjectLocalStudioStateStore(mapper),
                                            setups,
                                            backend,
                                            access,
                                            executor,
                                            AutomationConnectionLifecycle.none(),
                                            AgentIntegrationPreparation.unavailable(),
                                            null,
                                            null,
                                            authoring);
                    var h =
                            support.launch(
                                    catalog,
                                    known,
                                    setups,
                                    windows,
                                    noRuntimeSettings(),
                                    null,
                                    sessions)) {
                open(h, project);
                var inspector = selectArenaObject(h.stage(), "Beacon Workshop", "Chooser test");
                await(() ->
                        fx(() ->
                                inspector.lookup("#sprite-choose") instanceof Button button
                                        && !button.isDisabled()));
                fx(() -> {
                    assertBehaviourAddHeader(inspector);
                    var pane = (TitledPane) inspector.lookup("#behaviours-section");
                    boolean expanded = pane.isExpanded();
                    var add = (Button) inspector.lookup("#attach-behaviour");
                    add.fire();
                    add.fireEvent(
                            new MouseEvent(
                                    MouseEvent.MOUSE_CLICKED,
                                    1,
                                    1,
                                    1,
                                    1,
                                    MouseButton.PRIMARY,
                                    1,
                                    false,
                                    false,
                                    false,
                                    false,
                                    false,
                                    false,
                                    false,
                                    false,
                                    false,
                                    true,
                                    null));
                    assertEquals(expanded, pane.isExpanded());
                    var picker =
                            Window.getWindows().stream()
                                    .filter(w ->
                                            w.isShowing()
                                                    && w.getScene() != null
                                                    && w.getScene().lookup("#behaviour-search")
                                                            != null)
                                    .findFirst()
                                    .orElseThrow();
                    picker.hide();
                    return null;
                });
                var arenaSplit = selectArenas(h.stage());
                var initialDividers = fx(arenaSplit::getDividerPositions);
                fx(() -> {
                    arenaSplit.setDividerPositions(.45, .68);
                    return null;
                });
                await(() -> fx(() -> inspector.getWidth() > 260));
                fx(() -> {
                    assertBehaviourAddHeader(inspector);
                    arenaSplit.setDividerPositions(initialDividers);
                    return null;
                });
                foreground(h.stage());
                var addPoint =
                        fx(() -> {
                            inspector.setVvalue(0);
                            var button = (Button) inspector.lookup("#attach-behaviour");
                            var bounds = button.localToScreen(button.getBoundsInLocal());
                            return new Point2D(bounds.getCenterX(), bounds.getCenterY());
                        });
                fx(() -> {
                    var robot = new Robot();
                    robot.mouseMove(addPoint);
                    robot.mouseClick(MouseButton.PRIMARY);
                    return null;
                });
                await(() ->
                        fx(() ->
                                Window.getWindows().stream()
                                        .anyMatch(w ->
                                                w.isShowing()
                                                        && w.getScene() != null
                                                        && w.getScene().lookup("#behaviour-search")
                                                                != null)));
                fx(() -> {
                    assertTrue(((TitledPane) inspector.lookup("#behaviours-section")).isExpanded());
                    Window.getWindows().stream()
                            .filter(w ->
                                    w.isShowing()
                                            && w.getScene() != null
                                            && w.getScene().lookup("#behaviour-search") != null)
                            .findFirst()
                            .orElseThrow()
                            .hide();
                    return null;
                });
                for (boolean confirm : new boolean[] {false, true}) {
                    Platform.runLater(() -> ((Button) inspector.lookup("#sprite-choose")).fire());
                    await(() ->
                            fx(() ->
                                    Window.getWindows().stream()
                                            .anyMatch(window ->
                                                    window.isShowing()
                                                            && window.getScene() != null
                                                            && window.getScene()
                                                                            .lookup(
                                                                                    "#sprite-selection-dialog")
                                                                    != null)));
                    var pane =
                            fx(() ->
                                    (DialogPane)
                                            Window.getWindows().stream()
                                                    .filter(Window::isShowing)
                                                    .map(Window::getScene)
                                                    .filter(Objects::nonNull)
                                                    .map(s -> s.lookup("#sprite-selection-dialog"))
                                                    .filter(Objects::nonNull)
                                                    .findFirst()
                                                    .orElseThrow());
                    await(() ->
                            fx(() ->
                                    pane.lookup("#sprite-selection-bank")
                                                    instanceof ComboBox<?> bank
                                            && !bank.isDisabled()));
                    fx(() -> {
                        var bank = (ComboBox<BankOption>) pane.lookup("#sprite-selection-bank");
                        assertEquals(
                                1,
                                bank.getItems().size(),
                                "Only published sprite banks are offered");
                        assertNull(
                                bank.getValue(),
                                "Legacy tileset selection is not offered or silently replaced");
                        assertTrue(pane.lookupButton(ButtonType.OK).isDisabled());
                        bank.setValue(
                                bank.getItems().stream()
                                        .filter(item ->
                                                item.id()
                                                        .toString()
                                                        .equals(
                                                                "baec0001-2026-4000-8000-000000000001"))
                                        .findFirst()
                                        .orElseThrow());
                        return null;
                    });
                    await(() ->
                            fx(() ->
                                    pane.lookup("#sprite-selection-atlas") != null
                                            && pane.lookupAll(".toggle-button").stream()
                                                    .anyMatch(node ->
                                                            "sprite-selection-palette-original:workshop"
                                                                    .equals(node.getId()))));
                    fx(() -> {
                        ((ToggleButton)
                                        pane.lookupAll(".toggle-button").stream()
                                                .filter(node ->
                                                        "sprite-selection-palette-original:workshop"
                                                                .equals(node.getId()))
                                                .findFirst()
                                                .orElseThrow())
                                .fire();
                        var atlas = (Canvas) pane.lookup("#sprite-selection-atlas");
                        atlas.getOnMouseClicked()
                                .handle(
                                        new MouseEvent(
                                                MouseEvent.MOUSE_CLICKED,
                                                500,
                                                400,
                                                500,
                                                400,
                                                MouseButton.PRIMARY,
                                                1,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                true,
                                                null));
                        assertTrue(
                                pane.lookupButton(ButtonType.OK).isDisabled(),
                                "empty atlas space cannot be confirmed");
                        atlas.getOnMouseClicked()
                                .handle(
                                        new MouseEvent(
                                                MouseEvent.MOUSE_CLICKED,
                                                260,
                                                200,
                                                260,
                                                200,
                                                MouseButton.PRIMARY,
                                                1,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                false,
                                                true,
                                                null));
                        assertFalse(
                                pane.lookupButton(ButtonType.OK).isDisabled(),
                                "lower part of the 64×256 rack must be selectable");
                        var buttonType =
                                pane.getButtonTypes().stream()
                                        .filter(type ->
                                                type.getButtonData()
                                                        == (confirm
                                                                ? ButtonBar.ButtonData.OK_DONE
                                                                : ButtonBar.ButtonData
                                                                        .CANCEL_CLOSE))
                                        .findFirst()
                                        .orElseThrow();
                        ((Button) pane.lookupButton(buttonType)).fire();
                        return null;
                    });
                    await(() ->
                            fx(() ->
                                    pane.getScene() == null
                                            || !pane.getScene().getWindow().isShowing()));
                    if (!confirm) {
                        fx(() -> {
                            assertFalse(inspector.lookup("#inspector-apply").isVisible());
                            return null;
                        });
                        var unchanged =
                                StreamSupport.stream(
                                                mapper.readTree(path.toFile())
                                                        .path("gameObjects")
                                                        .spliterator(),
                                                false)
                                        .filter(object ->
                                                object.path("id").asText().equals("chooser-test"))
                                        .findFirst()
                                        .orElseThrow()
                                        .path("behaviourProperties")
                                        .path("SpriteRenderer");
                        assertEquals(
                                "baec0001-2026-4000-8000-000000000004",
                                unchanged.path("tile").path("bank").asText());
                        assertEquals("floor", unchanged.path("tile").path("member").asText());
                    }
                }
                await(() -> fx(() -> inspector.lookup("#inspector-apply").isVisible()));
                fx(() -> {
                    ((Button) inspector.lookup("#inspector-apply")).fire();
                    return null;
                });
                await(() ->
                        StreamSupport.stream(
                                        mapper.readTree(path.toFile())
                                                .path("gameObjects")
                                                .spliterator(),
                                        false)
                                .anyMatch(object ->
                                        object.path("id").asText().equals("chooser-test")
                                                && object.path("behaviourProperties")
                                                        .path("SpriteRenderer")
                                                        .path("tile")
                                                        .path("member")
                                                        .asText()
                                                        .equals("equipment_rack")));
                var saved = mapper.readTree(path.toFile()).path("gameObjects");
                var chosen =
                        StreamSupport.stream(saved.spliterator(), false)
                                .filter(object -> object.path("id").asText().equals("chooser-test"))
                                .findFirst()
                                .orElseThrow()
                                .path("behaviourProperties")
                                .path("SpriteRenderer");
                assertEquals("equipment_rack", chosen.path("tile").path("member").asText());
                assertEquals("original:workshop", chosen.path("palette").path("member").asText());
                await(() ->
                        fx(() ->
                                inspector.lookup("#sprite-pivot") instanceof Button button
                                        && !button.isDisabled()));
                fx(() -> {
                    var pivotX = (TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-x");
                    pivotX.setText("-1");
                    assertTrue(
                            ((Button) inspector.lookup("#inspector-apply")).isDisabled(),
                            "Pivot coordinates must be nonnegative");
                    pivotX.setText("0");
                    return null;
                });
                for (var theme : List.of(Theme.DARK, Theme.LIGHT)) {
                    changeFilesAppearance(h, theme, 1);
                    fx(() -> {
                        var copyId = (Button) inspector.lookup("#inspected-copy-id");
                        assertEquals("chooser-test", copyId.getTooltip().getText());
                        copyId.fire();
                        assertEquals("chooser-test", Clipboard.getSystemClipboard().getString());
                        assertNull(inspector.lookup("#inspected-id"));
                        assertNull(inspector.lookup("#inspected-arena"));
                        assertNull(inspector.lookup("#inspected-children"));
                        var sample = (Button) inspector.lookup("#sprite-choose");
                        assertEquals(sample.getWidth(), sample.getHeight(), 1.0);
                        assertTrue(sample.getWidth() <= 184);
                        var axisX = inspector.lookup("#behaviour-SpriteRenderer-pivot-x-axis");
                        var axisY = inspector.lookup("#behaviour-SpriteRenderer-pivot-y-axis");
                        assertNotNull(axisX);
                        assertNotNull(axisY);
                        assertTrue(
                                ((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-x"))
                                                .getWidth()
                                        >= 30);
                        assertTrue(
                                ((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-y"))
                                                .getWidth()
                                        >= 30);
                        assertTrue(((TextField) inspector.lookup("#transform-x")).getWidth() >= 30);
                        assertEquals(
                                ((TextField) inspector.lookup("#transform-x")).getWidth(),
                                ((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-x"))
                                        .getWidth(),
                                1.0);
                        assertEquals(
                                ((TextField) inspector.lookup("#transform-y")).getWidth(),
                                ((TextField) inspector.lookup("#behaviour-SpriteRenderer-pivot-y"))
                                        .getWidth(),
                                1.0);
                        assertEquals(
                                axisX.localToScene(axisX.getBoundsInLocal()).getMinY(),
                                axisY.localToScene(axisY.getBoundsInLocal()).getMinY(),
                                1);
                        assertTrue(
                                inspector
                                                .lookup("#sprite-pivot")
                                                .localToScene(
                                                        inspector
                                                                .lookup("#sprite-pivot")
                                                                .getBoundsInLocal())
                                                .getMinY()
                                        > axisX.localToScene(axisX.getBoundsInLocal()).getMaxY());
                        return null;
                    });
                    fx(() -> {
                        inspector.setVvalue(0);
                        return null;
                    });
                    capture(h.stage(), "sprite-inspector-header-" + theme.name().toLowerCase());
                    fx(() -> {
                        inspector.setVvalue(1);
                        return null;
                    });
                    capture(h.stage(), "sprite-inspector-" + theme.name().toLowerCase());
                    Platform.runLater(() -> ((Button) inspector.lookup("#sprite-choose")).fire());
                    await(() ->
                            fx(() ->
                                    Window.getWindows().stream()
                                            .anyMatch(window ->
                                                    window.isShowing()
                                                            && window.getScene() != null
                                                            && window.getScene()
                                                                            .lookup(
                                                                                    "#sprite-selection-dialog")
                                                                    != null)));
                    var selectionPane =
                            fx(() ->
                                    (DialogPane)
                                            Window.getWindows().stream()
                                                    .filter(Window::isShowing)
                                                    .map(Window::getScene)
                                                    .filter(Objects::nonNull)
                                                    .map(s -> s.lookup("#sprite-selection-dialog"))
                                                    .filter(Objects::nonNull)
                                                    .findFirst()
                                                    .orElseThrow());
                    await(() ->
                            fx(() ->
                                    selectionPane.lookupAll(".toggle-button").stream()
                                            .anyMatch(node ->
                                                    "sprite-selection-palette-original:workshop"
                                                            .equals(node.getId()))));
                    capture(
                            fx(() -> selectionPane.getScene().getWindow()),
                            "sprite-atlas-" + theme.name().toLowerCase());
                    fx(() -> {
                        assertTrue(selectionPane.getStyleClass().contains("studio-root"));
                        assertTrue(
                                selectionPane.getStylesheets().stream()
                                        .anyMatch(css ->
                                                css.endsWith(
                                                        theme.dark() ? "dark.css" : "light.css")));
                        ((Button) selectionPane.lookupButton(ButtonType.CANCEL)).fire();
                        return null;
                    });
                    await(() ->
                            fx(() ->
                                    selectionPane.getScene() == null
                                            || !selectionPane.getScene().getWindow().isShowing()));
                    Platform.runLater(() -> ((Button) inspector.lookup("#sprite-pivot")).fire());
                    await(() ->
                            fx(() ->
                                    Window.getWindows().stream()
                                            .anyMatch(window ->
                                                    window.isShowing()
                                                            && window.getScene() != null
                                                            && window.getScene()
                                                                            .lookup(
                                                                                    "#sprite-pivot-dialog")
                                                                    != null)));
                    var pivotPane =
                            fx(() ->
                                    (DialogPane)
                                            Window.getWindows().stream()
                                                    .filter(Window::isShowing)
                                                    .map(Window::getScene)
                                                    .filter(Objects::nonNull)
                                                    .map(s -> s.lookup("#sprite-pivot-dialog"))
                                                    .filter(Objects::nonNull)
                                                    .findFirst()
                                                    .orElseThrow());
                    capture(
                            fx(() -> pivotPane.getScene().getWindow()),
                            "sprite-pivot-" + theme.name().toLowerCase());
                    fx(() -> {
                        assertTrue(pivotPane.getStyleClass().contains("studio-root"));
                        assertTrue(
                                pivotPane.getStylesheets().stream()
                                        .anyMatch(css ->
                                                css.endsWith(
                                                        theme.dark() ? "dark.css" : "light.css")));
                        assertNotNull(pivotPane.lookup("#sprite-pivot-marker"));
                        return null;
                    });
                    await(() ->
                            fx(() ->
                                    ((Slider) pivotPane.lookup("#sprite-pivot-zoom")).getValue()
                                            < 4));
                    fx(() -> {
                        ((Slider) pivotPane.lookup("#sprite-pivot-zoom")).setValue(4);
                        return null;
                    });
                    await(() ->
                            fx(() -> {
                                var scroll = (ScrollPane) pivotPane.lookup("#sprite-pivot-scroll");
                                return scroll.getContent().getLayoutBounds().getHeight()
                                        > scroll.getViewportBounds().getHeight() + 100;
                            }));
                    for (var corner : List.of("topLeft", "topRight", "bottomLeft", "bottomRight")) {
                        int expectedX = corner.endsWith("Right") ? 63 : 0;
                        int expectedY = corner.startsWith("bottom") ? 255 : 0;
                        fx(() -> {
                            ((Button) pivotPane.lookup("#sprite-pivot-" + corner)).fire();
                            var text =
                                    ((Label) pivotPane.lookup("#sprite-pivot-position")).getText();
                            assertTrue(
                                    text.contains("(" + expectedX + ", " + expectedY + ")"), text);
                            return null;
                        });
                        if (expectedY == 255)
                            await(() ->
                                    fx(() ->
                                            ((ScrollPane) pivotPane.lookup("#sprite-pivot-scroll"))
                                                            .getVvalue()
                                                    > 0.9));
                        else
                            await(() ->
                                    fx(() ->
                                            ((ScrollPane) pivotPane.lookup("#sprite-pivot-scroll"))
                                                            .getVvalue()
                                                    < 0.1));
                    }
                    fx(() -> {
                        ((Button) pivotPane.lookupButton(ButtonType.OK)).fire();
                        return null;
                    });
                    await(() ->
                            fx(() ->
                                    pivotPane.getScene() == null
                                            || !pivotPane.getScene().getWindow().isShowing()));
                }
                await(() ->
                        fx(() ->
                                inspector.lookup("#behaviour-OffsetFixture-displacement-x")
                                        != null));
                fx(() -> {
                    ((TextField) inspector.lookup("#behaviour-OffsetFixture-displacement-x"))
                            .setText("1.5");
                    assertTrue(
                            ((Button) inspector.lookup("#inspector-apply")).isDisabled(),
                            "Vec2 authoring accepts integers only");
                    ((TextField) inspector.lookup("#behaviour-OffsetFixture-displacement-x"))
                            .setText("7");
                    ((TextField) inspector.lookup("#behaviour-OffsetFixture-displacement-y"))
                            .setText("9");
                    ((Button) inspector.lookup("#inspector-apply")).fire();
                    return null;
                });
                await(() ->
                        StreamSupport.stream(
                                        mapper.readTree(path.toFile())
                                                .path("gameObjects")
                                                .spliterator(),
                                        false)
                                .anyMatch(object ->
                                        object.path("id").asText().equals("chooser-test")
                                                && object.path("behaviourProperties")
                                                                .path("SpriteRenderer")
                                                                .path("pivot")
                                                                .path("x")
                                                                .asInt()
                                                        == 63
                                                && object.path("behaviourProperties")
                                                                .path("SpriteRenderer")
                                                                .path("pivot")
                                                                .path("y")
                                                                .asInt()
                                                        == 255));
                var savedOffset =
                        StreamSupport.stream(
                                        mapper.readTree(path.toFile())
                                                .path("gameObjects")
                                                .spliterator(),
                                        false)
                                .filter(object -> object.path("id").asText().equals("chooser-test"))
                                .findFirst()
                                .orElseThrow()
                                .path("behaviourProperties")
                                .path("OffsetFixture")
                                .path("displacement");
                assertEquals(7, savedOffset.path("x").asInt());
                assertEquals(9, savedOffset.path("y").asInt());
                var split = selectArenas(h.stage());
                var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
                fx(() -> {
                    var sceneNode =
                            tree.getRoot().getChildren().stream()
                                    .filter(item -> "Beacon Workshop".equals(item.getValue()))
                                    .findFirst()
                                    .orElseThrow();
                    sceneNode.setExpanded(true);
                    var ui =
                            sceneNode.getChildren().stream()
                                    .filter(item -> "UI".equals(item.getValue()))
                                    .findFirst()
                                    .orElseThrow();
                    ui.setExpanded(true);
                    var indicators =
                            ui.getChildren().stream()
                                    .filter(item -> "Beacon indicators".equals(item.getValue()))
                                    .findFirst()
                                    .orElseThrow();
                    indicators.setExpanded(true);
                    tree.getSelectionModel()
                            .select(
                                    indicators.getChildren().stream()
                                            .filter(item ->
                                                    "Beacon 1 status".equals(item.getValue()))
                                            .findFirst()
                                            .orElseThrow());
                    return null;
                });
                await(() ->
                        fx(() ->
                                split.lookup("#ui-inspected-copy-id") != null
                                        && split.lookup("#behaviours-section-title") != null));
                await(() ->
                        fx(() ->
                                split.lookup("#ui-behaviour-vector-ui-test-displacement-x")
                                        != null));
                fx(() -> {
                    var copyId = (Button) split.lookup("#ui-inspected-copy-id");
                    assertEquals("beacon_status_1", copyId.getTooltip().getText());
                    copyId.fire();
                    assertEquals("beacon_status_1", Clipboard.getSystemClipboard().getString());
                    assertNull(split.lookup("#ui-inspected-id"));
                    assertBehaviourAddHeader(split);
                    var pane = (TitledPane) split.lookup("#behaviours-section");
                    boolean expanded = pane.isExpanded();
                    ((Button) split.lookup("#attach-behaviour")).fire();
                    assertEquals(expanded, pane.isExpanded());
                    var picker =
                            Window.getWindows().stream()
                                    .filter(w ->
                                            w.isShowing()
                                                    && w.getScene() != null
                                                    && w.getScene().lookup("#behaviour-search")
                                                            != null)
                                    .findFirst()
                                    .orElseThrow();
                    picker.hide();
                    return null;
                });
                fx(() -> {
                    ((TextField) split.lookup("#ui-behaviour-vector-ui-test-displacement-x"))
                            .setText("2.5");
                    assertTrue(
                            ((Button) split.lookup("#inspector-apply")).isDisabled(),
                            "UI Vec2 authoring accepts integers only");
                    ((TextField) split.lookup("#ui-behaviour-vector-ui-test-displacement-x"))
                            .setText("3");
                    ((TextField) split.lookup("#ui-behaviour-vector-ui-test-displacement-y"))
                            .setText("4");
                    ((Button) split.lookup("#inspector-apply")).fire();
                    return null;
                });
                await(() ->
                        mapper.readTree(path.toFile())
                                .path("ui")
                                .get(0)
                                .path("children")
                                .get(0)
                                .path("behaviours")
                                .toString()
                                .contains("\"displacement\""));
                var savedUI =
                        mapper.readTree(path.toFile())
                                .path("ui")
                                .get(0)
                                .path("children")
                                .get(0)
                                .path("behaviours");
                var savedUIVector =
                        StreamSupport.stream(savedUI.spliterator(), false)
                                .filter(item -> item.path("id").asText().equals("vector-ui-test"))
                                .findFirst()
                                .orElseThrow()
                                .path("vectors")
                                .path("displacement");
                assertEquals(3, savedUIVector.path("x").asInt());
                assertEquals(4, savedUIVector.path("y").asInt());
            }
        }
    }

    private static void assertBehaviourAddHeader(Parent root) {
        var add = (Button) root.lookup("#attach-behaviour");
        var title = root.lookup("#behaviours-section-title");
        assertNotNull(add);
        assertNotNull(title);
        assertTrue(add.getText() == null || add.getText().isEmpty());
        assertNotNull(add.getTooltip());
        assertFalse(add.getAccessibleText().isBlank());
        var header = (HBox) add.getParent();
        assertEquals(
                header.getWidth(),
                add.getBoundsInParent().getMaxX(),
                1.0,
                "Add is anchored to the right of the header");
        assertTrue(
                add.localToScene(add.getBoundsInLocal()).getMinX()
                        >= title.localToScene(title.getBoundsInLocal()).getMaxX());
    }

    @Test
    void inspectorReordersAndCollapsesBehaviours() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Ordering",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                2,
                                null));
        Files.writeString(
                project.rootPath().resolve("src/ordering.pbs"),
                """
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
        for (String name : List.of("First", "Second", "Third"))
            prefabDocument.attach(prefabRootId, name);
        var attachments =
                List.of(
                        new EditorScene.BehaviourUI("one", "OneUI", null, Map.of(), Map.of()),
                        new EditorScene.BehaviourUI("two", "TwoUI", null, Map.of(), Map.of()),
                        new EditorScene.BehaviourUI("three", "ThreeUI", null, Map.of(), Map.of()));
        scene.setUI(
                List.of(
                        new EditorScene.GameObjectUI(
                                "panel",
                                "Panel",
                                0,
                                0,
                                40,
                                40,
                                EditorScene.UIPoint.TOP_LEFT,
                                EditorScene.UIPoint.TOP_LEFT,
                                attachments,
                                List.of())));
        var windows = new JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var inspector = selectArenaObject(h.stage(), "Board", "Board object");
            var split = selectArenas(h.stage());
            fx(() -> {
                split.setDividerPositions(.40, .65);
                return null;
            });
            await(() ->
                    fx(() ->
                            inspector.lookup("#toggle-behaviour-First") instanceof Button
                                    && inspector.lookup("#behaviour-First-value")
                                            instanceof TextField));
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
            dragBehaviour(
                    h.stage(),
                    inspector,
                    "#drag-behaviour-header-First",
                    "#behaviour-header-Third",
                    true);
            assertEquals(List.of("First", "Second", "Third"), scene.load().getFirst().behaviours());
            fx(() -> {
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertEquals(
                        "9", ((TextField) inspector.lookup("#behaviour-First-value")).getText());
                ((TextField) inspector.lookup("#behaviour-First-value")).setText("4");
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                return null;
            });
            dragBehaviour(
                    h.stage(),
                    inspector,
                    "#drag-behaviour-header-First",
                    "#behaviour-header-Third",
                    true);
            await(() ->
                    scene.load()
                            .getFirst()
                            .behaviours()
                            .equals(List.of("Second", "Third", "First")));
            await(() ->
                    fx(() ->
                            behaviourNames(inspector).equals(List.of("Second", "Third", "First"))));
            fx(() -> {
                assertEquals("+", ((Button) inspector.lookup("#toggle-behaviour-First")).getText());
                ((Button) inspector.lookup("#toggle-behaviour-First")).fire();
                assertEquals(
                        "4", ((TextField) inspector.lookup("#behaviour-First-value")).getText());
                return null;
            });

            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            fx(() -> {
                var arena =
                        tree.getRoot().getChildren().stream()
                                .filter(item -> "Board".equals(item.getValue()))
                                .findFirst()
                                .orElseThrow();
                var ui =
                        arena.getChildren().stream()
                                .filter(item -> "UI".equals(item.getValue()))
                                .findFirst()
                                .orElseThrow();
                ui.setExpanded(true);
                tree.getSelectionModel().select(ui.getChildren().getFirst());
                return null;
            });
            await(() ->
                    fx(() ->
                            inspector.lookup("#toggle-behaviour-ui-one") instanceof Button
                                    && inspector.lookup("#ui-behaviour-one-value")
                                            instanceof TextField));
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
            dragBehaviour(
                    h.stage(),
                    inspector,
                    "#drag-behaviour-ui-header-one",
                    "#behaviour-ui-header-three",
                    true);
            await(() ->
                    scene.composition().ui().getFirst().behaviours().stream()
                            .map(EditorScene.BehaviourUI::id)
                            .toList()
                            .equals(List.of("two", "three", "one")));
            await(() ->
                    fx(() ->
                            inspector.lookup("#toggle-behaviour-ui-one") instanceof Button button
                                    && "+".equals(button.getText())));

            var prefabSplit = selectPrefabs(h.stage());
            await(() ->
                    fx(() ->
                            prefabSplit.lookup("#toggle-behaviour-Third") instanceof Button button
                                    && !button.isDisabled()));
            fx(() -> {
                prefabSplit.setDividerPositions(.40, .65);
                for (String type : List.of("First", "Second", "Third"))
                    ((Button) prefabSplit.lookup("#toggle-behaviour-" + type)).fire();
                return null;
            });
            dragBehaviour(
                    h.stage(),
                    prefabSplit,
                    "#drag-behaviour-header-Third",
                    "#behaviour-header-First",
                    false);
            await(() ->
                    prefabDocument
                            .load()
                            .getFirst()
                            .behaviours()
                            .equals(List.of("Third", "First", "Second")));
            closeProject(h);
            open(h, project);
            assertEquals(List.of("Second", "Third", "First"), scene.load().getFirst().behaviours());
            assertEquals(
                    List.of("two", "three", "one"),
                    scene.composition().ui().getFirst().behaviours().stream()
                            .map(EditorScene.BehaviourUI::id)
                            .toList());
            assertEquals(
                    List.of("Third", "First", "Second"),
                    prefabs.open(prefab).load().getFirst().behaviours());
        }
    }

    private static void dragBehaviour(
            Stage stage,
            Parent inspector,
            String handleSelector,
            String targetSelector,
            boolean after)
            throws Exception {
        foreground(stage);
        var points =
                fx(() -> {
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
                    return List.of(
                            new Point2D(handleBounds.getCenterX(), handleBounds.getCenterY()),
                            new Point2D(
                                    targetBounds.getCenterX(),
                                    after
                                            ? targetBounds.getMaxY() - 3
                                            : targetBounds.getMinY() + 3));
                });
        StudioDesktopRobotSupport.dragDivider(points.getFirst(), points.getLast());
    }

    @Test
    void beaconWorkshopValidatesUIReferencesAtTheirFields() throws Exception {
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
        Files.writeString(
                source,
                text.replace(
                        glyphReference,
                        glyphReference
                                + "\n    [BehaviourRef(target=\"GlyphUI\", allowMissing=true)] peer: int;"));
        var scenePath = root.resolve("scenes/Beacon Workshop.json");
        var json = mapper.readTree(scenePath.toFile());
        var firstStatus = json.path("ui").get(0).path("children").get(0);
        var indicator = firstStatus.path("behaviours").findValuesAsText("type");
        assertTrue(indicator.contains("BeaconIndicatorUI"));
        for (var behaviour : firstStatus.path("behaviours")) {
            if ("BeaconIndicatorUI".equals(behaviour.path("type").asText())) {
                ((ObjectNode) behaviour).putObject("references");
            }
        }
        mapper.writeValue(scenePath.toFile(), json);
        var scene = ProjectSceneFiles.list(root).getFirst();
        var component = scene.composition().ui().getFirst().children().getFirst();
        var attachment =
                component.behaviours().stream()
                        .filter(behaviour -> "BeaconIndicatorUI".equals(behaviour.type()))
                        .findFirst()
                        .orElseThrow();
        String id = attachment.id();
        String glyphId =
                component.behaviours().stream()
                        .filter(behaviour -> "GlyphUI".equals(behaviour.type()))
                        .findFirst()
                        .orElseThrow()
                        .id();
        String indicatorBlock = "#ui-behaviour-block-" + id;
        String glyphBlock = "#ui-behaviour-block-" + glyphId;
        String terminal = "#ui-behaviour-" + id + "-terminal";
        String glyph = "#ui-behaviour-" + id + "-glyph";
        String terminalError = "#ui-error-" + id + "-terminal";
        String glyphError = "#ui-error-" + id + "-glyph";
        String peerError = "#ui-error-" + id + "-peer";
        var windows = new JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            var project = catalog.openProject(root);
            open(h, project);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() ->
                    fx(() ->
                            tree.getRoot().getChildren().stream()
                                    .anyMatch(item -> "Beacon Workshop".equals(item.getValue()))));
            var arena =
                    fx(() ->
                            tree.getRoot().getChildren().stream()
                                    .filter(item -> "Beacon Workshop".equals(item.getValue()))
                                    .findFirst()
                                    .orElseThrow());
            fx(() -> {
                arena.setExpanded(true);
                return null;
            });
            await(() ->
                    fx(() ->
                            arena.getChildren().stream()
                                    .anyMatch(item -> "UI".equals(item.getValue()))));
            fx(() -> {
                var ui =
                        arena.getChildren().stream()
                                .filter(item -> "UI".equals(item.getValue()))
                                .findFirst()
                                .orElseThrow();
                ui.setExpanded(true);
                var indicators =
                        ui.getChildren().stream()
                                .filter(item -> "Beacon indicators".equals(item.getValue()))
                                .findFirst()
                                .orElseThrow();
                indicators.setExpanded(true);
                tree.getSelectionModel()
                        .select(
                                indicators.getChildren().stream()
                                        .filter(item -> "Beacon 1 status".equals(item.getValue()))
                                        .findFirst()
                                        .orElseThrow());
                return null;
            });
            await(() ->
                    fx(() ->
                            split.lookup(terminalError) != null
                                    && split.lookup(glyphError) != null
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
                ((TextField) split.lookup("#ui-width"))
                        .setText(Integer.toString(component.width()));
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
                ((TextField) split.lookup("#ui-width"))
                        .setText(Integer.toString(component.width()));
                assertFalse(((Button) split.lookup("#inspector-apply")).isDisabled());
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> {
                var saved =
                        scene
                                .composition()
                                .ui()
                                .getFirst()
                                .children()
                                .getFirst()
                                .behaviours()
                                .stream()
                                .filter(behaviour -> behaviour.id().equals(id))
                                .findFirst()
                                .orElseThrow();
                return "beacon1"
                                .equals(
                                        saved.references()
                                                .getOrDefault(
                                                        "terminal",
                                                        new EditorScene.BehaviourReferenceTarget(
                                                                null))
                                                .objectId())
                        && "beacon_status_1"
                                .equals(
                                        saved.references()
                                                .getOrDefault(
                                                        "glyph",
                                                        new EditorScene.BehaviourReferenceTarget(
                                                                null))
                                                .objectId());
            });
            closeProject(h);
            open(h, project);
            var saved =
                    ProjectSceneFiles.list(root)
                            .getFirst()
                            .composition()
                            .ui()
                            .getFirst()
                            .children()
                            .getFirst()
                            .behaviours()
                            .stream()
                            .filter(behaviour -> behaviour.id().equals(id))
                            .findFirst()
                            .orElseThrow();
            assertEquals("beacon1", saved.references().get("terminal").objectId());
            assertEquals("beacon_status_1", saved.references().get("glyph").objectId());
            assertFalse(saved.references().containsKey("peer"));
        }
    }

    private static void assertHatchedBehaviour(
            Parent container, String selector, boolean expected) {
        container.applyCss();
        var block = (Region) container.lookup(selector);
        assertNotNull(block, selector);
        var invalid = PseudoClass.getPseudoClass("invalid");
        assertEquals(expected, block.getPseudoClassStates().contains(invalid), selector);
        if (expected) {
            assertNotNull(block.getBackground(), selector);
            var paint = block.getBackground().getFills().getFirst().getFill();
            var gradient = assertInstanceOf(LinearGradient.class, paint, selector);
            assertEquals(CycleMethod.REPEAT, gradient.getCycleMethod(), selector);
            assertTrue(
                    gradient.getStops().stream()
                            .map(Stop::getColor)
                            .anyMatch(color ->
                                    color.getRed() > color.getGreen()
                                            && color.getRed() > color.getBlue()),
                    selector);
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

    private static <T> TreeItem<T> gameplay(TreeItem<T> scene) {
        return scene.getChildren().stream()
                .filter(child -> "Arena".equals(child.getValue()))
                .findFirst()
                .orElse(scene);
    }

    private static ScrollPane selectArenaObject(Stage stage, String arenaName, String objectName)
            throws Exception {
        var split = selectArenas(stage);
        var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
        await(() ->
                fx(() ->
                        tree.getRoot().getChildren().stream()
                                .anyMatch(item -> arenaName.equals(item.getValue()))));
        var arena =
                fx(() ->
                        tree.getRoot().getChildren().stream()
                                .filter(item -> arenaName.equals(item.getValue()))
                                .findFirst()
                                .orElseThrow());
        fx(() -> {
            arena.setExpanded(true);
            return null;
        });
        await(() ->
                fx(() ->
                        gameplay(arena).getChildren().stream()
                                .anyMatch(item -> objectName.equals(item.getValue()))));
        return fx(() -> {
            tree.getSelectionModel()
                    .select(
                            gameplay(arena).getChildren().stream()
                                    .filter(item -> objectName.equals(item.getValue()))
                                    .findFirst()
                                    .orElseThrow());
            return (ScrollPane) split.lookup("#game-object-inspector");
        });
    }

    @Test
    void composesBehaviourControlsAndPersistsTheSliderByItsSerializedKey() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var root = temporary.resolve("lights");
        Files.createDirectories(root.resolve("src/lights"));
        Files.copy(
                GameProjectFixture.sample("pong").resolve("prometeu.json"),
                root.resolve("prometeu.json"));
        writeInspectorProbes(root);
        var moduleCatalog =
                Files.createDirectories(root.resolve("src/lights/i18n"))
                        .resolve("pt-BR.properties");
        Files.writeString(
                moduleCatalog, "blink.ticks=Ticks por mudança\nblink.tip=Tempo entre mudanças\n");
        Files.writeString(
                root.resolve("src/controls.pbs"),
                """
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
        assertEquals(
                "Ticks por mudança",
                schema.label(Locale.forLanguageTag("pt-BR"), "halfPeriodTicks"));
        assertEquals("Ticks per change", schema.label(Locale.FRENCH, "halfPeriodTicks"));
        var windows = new JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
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
                assertEquals(
                        "4", ((TextField) pane.lookup("#behaviour-Controls-stepped")).getText());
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
            await(() ->
                    mapper.readTree(location)
                                    .at(
                                            "/gameObjects/0/behaviourProperties/BlinkLight/halfPeriodTicks")
                                    .asInt()
                            == 47);
            closeProject(h);
            open(h, project);
            var reopened = selectArenaObject(h.stage(), "Board", "Lamp");
            await(() ->
                    fx(() ->
                            reopened.lookup(blink + "-slider") instanceof Slider s
                                    && s.getValue() == 47));
            fx(() -> {
                h.window().openPreferences();
                return null;
            });
            var preferences = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.PORTUGUESE);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() ->
                    fx(() ->
                            "Ticks por mudança"
                                    .equals(
                                            reopened.lookup(blink + "-slider")
                                                    .getAccessibleText())));
            fx(() -> {
                var input = (TextField) reopened.lookup(blink);
                assertEquals("47", input.getText());
                assertEquals("Tempo entre mudanças", input.getTooltip().getText());
                h.window().openPreferences();
                return null;
            });
            var englishPreferences = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>)
                                englishPreferences.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.ENGLISH);
                return null;
            });
            fire(englishPreferences, "settings-apply");
            await(() ->
                    fx(() ->
                            "Ticks per change"
                                    .equals(
                                            reopened.lookup(blink + "-slider")
                                                    .getAccessibleText())));
            fx(() -> {
                var input = (TextField) reopened.lookup(blink);
                assertEquals("47", input.getText());
                assertEquals("Time between changes", input.getTooltip().getText());
                return null;
            });
            var split = selectArenas(h.stage());
            fx(() -> {
                split.setDividerPositions(.52, .72);
                reopened.setVvalue(1);
                return null;
            });
            capture(h.stage(), "arena-configurable-fields");
        }
    }

    @Test
    void authorsGameObjectsAndRestoresPanelWidthsByProject() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var first =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Workshop",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                2,
                                null));
        var second =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Other project",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                2,
                                null));
        var windows = new JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, first);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() ->
                    fx(() ->
                            "No Scenes in this project"
                                    .equals(tree.getRoot().getChildren().getFirst().getValue())));
            assertArrayEquals(new double[] {.70, .85}, fx(split::getDividerPositions), .012);
            createInHierarchy(split, "newArena", "Arena A");
            await(() -> fx(() -> selectedName(tree, "Arena A")));
            await(() ->
                    fx(() ->
                            !tree.getRoot().getChildren().getFirst().getChildren().isEmpty()
                                    && "Arena"
                                            .equals(
                                                    tree.getRoot()
                                                            .getChildren()
                                                            .getFirst()
                                                            .getChildren()
                                                            .getFirst()
                                                            .getValue())));
            fx(() -> {
                tree.getSelectionModel()
                        .select(tree.getRoot().getChildren().getFirst().getChildren().getFirst());
                return null;
            });
            createInHierarchy(split, "newObject", "Room");
            await(() -> fx(() -> selectedName(tree, "Room")));
            fx(() -> {
                tree.getSelectionModel()
                        .select(tree.getRoot().getChildren().getFirst().getChildren().getFirst());
                return null;
            });
            createInHierarchy(split, "newObject", "Robot");
            await(() -> fx(() -> selectedName(tree, "Robot")));
            String robotId =
                    fx(() -> ((Button) split.lookup("#inspected-copy-id")).getTooltip().getText());
            hierarchyCommand(split, "moveUp");
            await(() ->
                    fx(() ->
                            "Robot"
                                    .equals(
                                            tree.getRoot()
                                                    .getChildren()
                                                    .getFirst()
                                                    .getChildren()
                                                    .getFirst()
                                                    .getChildren()
                                                    .getFirst()
                                                    .getValue())));
            foreground(h.stage());
            fx(() -> {
                tree.addEventFilter(
                        MouseEvent.MOUSE_PRESSED,
                        event -> System.out.println("NATIVE PRESS " + event.getTarget()));
                tree.addEventFilter(
                        MouseEvent.DRAG_DETECTED,
                        event -> System.out.println("NATIVE DRAG " + event.getTarget()));
                tree.addEventFilter(
                        DragEvent.DRAG_DROPPED,
                        event -> System.out.println("NATIVE DROP " + event.getTarget()));
                tree.applyCss();
                tree.layout();
                return null;
            });
            var nativeStart = cellCenter(tree, "Robot");
            var nativeEnd = cellCenter(tree, "Room");
            System.out.println("NATIVE COORDINATES " + nativeStart + " -> " + nativeEnd);
            StudioDesktopRobotSupport.dragDivider(nativeStart, nativeEnd);
            System.out.println("NATIVE POINTER " + fx(() -> new Robot().getMousePosition()));
            await(() ->
                    fx(() ->
                            selectedName(tree, "Robot")
                                    && "Room"
                                            .equals(
                                                    tree.getSelectionModel()
                                                            .getSelectedItem()
                                                            .getParent()
                                                            .getValue())));
            exercisePositionEditor(split);
            capture(h.stage(), "arena-position-editor");
            fx(() -> {
                assertEquals(
                        robotId,
                        ((Button) split.lookup("#inspected-copy-id")).getTooltip().getText());
                ((TextField) split.lookup("#inspected-name")).setText("Repair robot");
                ((TextField) split.lookup("#transform-rotation")).setText("45");
                ((TextField) split.lookup("#transform-scale-y")).setText("2");
                ((Button) split.lookup("#inspector-apply")).fire();
                return null;
            });
            await(() -> fx(() -> selectedName(tree, "Repair robot")));
            var dividerStart =
                    fx(() -> {
                        var divider =
                                split.lookupAll(".split-pane-divider").stream()
                                        .min(Comparator.comparingDouble(Node::getLayoutX))
                                        .orElseThrow();
                        var bounds = divider.getBoundsInLocal();
                        return divider.localToScreen(bounds.getCenterX(), bounds.getCenterY());
                    });
            StudioDesktopRobotSupport.dragDivider(dividerStart, dividerStart.subtract(100, 0));
            var positions = fx(split::getDividerPositions);
            assertTrue(positions[0] < .65);
            var store = new ProjectLocalStudioStateStore(mapper);
            await(() ->
                    Math.abs(store.load(first).arenaLayout().firstDivider() - positions[0]) < .012);
            closeProject(h);
            open(h, second);
            var other = selectArenas(h.stage());
            await(() -> fx(() -> other.getWidth() > 0));
            assertArrayEquals(new double[] {.70, .85}, fx(other::getDividerPositions), .012);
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
            await(() ->
                    fx(() ->
                            !reopenedTree
                                    .getRoot()
                                    .getChildren()
                                    .getFirst()
                                    .getChildren()
                                    .getFirst()
                                    .getChildren()
                                    .isEmpty()));
            fx(() -> {
                reopenedTree
                        .getRoot()
                        .getChildren()
                        .getFirst()
                        .getChildren()
                        .getFirst()
                        .getChildren()
                        .getFirst()
                        .setExpanded(true);
                return null;
            });
            foreground(h.stage());
            StudioDesktopRobotSupport.dragDivider(
                    cellCenter(reopenedTree, "Repair robot"), cellCenter(reopenedTree, "Arena"));
            await(() ->
                    fx(() ->
                            selectedName(reopenedTree, "Repair robot")
                                    && "Arena"
                                            .equals(
                                                    reopenedTree
                                                            .getSelectionModel()
                                                            .getSelectedItem()
                                                            .getParent()
                                                            .getValue())));
            closeProject(h);
            open(h, first);
            selectArenas(h.stage());
            var roots = ProjectSceneFiles.list(first.rootPath()).getFirst().load();
            assertEquals(
                    List.of("Room", "Repair robot"),
                    roots.stream().map(EditorScene.GameObject::name).toList());
            assertTrue(roots.getFirst().children().isEmpty());
            assertEquals(robotId, roots.getLast().id());
            assertEquals(new EditorScene.Transform(13, -4, 45, 1, 2), roots.getLast().transform());
        }
    }

    private static void exercisePositionEditor(SplitPane split) throws Exception {
        var dragStart =
                fx(() -> {
                    var x = (TextField) split.lookup("#transform-x");
                    var plus = (Button) split.lookup("#transform-x-increase");
                    var minus = (Button) split.lookup("#transform-x-decrease");
                    var apply = (Button) split.lookup("#inspector-apply");
                    var top = plus.localToScene(plus.getBoundsInLocal());
                    var bottom = minus.localToScene(minus.getBoundsInLocal());
                    assertTrue(top.getHeight() > 0 && top.getMaxY() <= bottom.getMinY() + 1);
                    if (plus.getParent().isVisible())
                        assertTrue(top.getMaxX() <= x.localToScene(x.getBoundsInLocal()).getMinX());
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
                    x.fireEvent(
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.DOWN,
                                    false,
                                    false,
                                    false,
                                    false));
                    assertEquals("11", x.getText());
                    x.fireEvent(
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.UP,
                                    false,
                                    false,
                                    false,
                                    false));
                    plus.fire();
                    assertEquals("13", x.getText());
                    var axis = split.lookup("#transform-y-axis");
                    var bounds = axis.getBoundsInLocal();
                    return axis.localToScreen(bounds.getCenterX(), bounds.getCenterY());
                });
        StudioDesktopRobotSupport.dragDivider(dragStart, dragStart.subtract(18, 0));
        assertEquals("-4", fx(() -> ((TextField) split.lookup("#transform-y")).getText()));
    }

    @Test
    void scenePlayOrdersLoadedRowsAndPreservesManualEntryAcrossReopen() throws Exception {
        var mapper = new ObjectMapper();
        var setups = new ProjectLocalStudioSetupStore(mapper);
        var catalog = new ProjectCatalogService(temporary.resolve("projects"), mapper, setups);
        var known = new KnownProjectsService(temporary.resolve("known.txt"), catalog);
        var project =
                catalog.createProject(
                        new ProjectCreationRequest(
                                "Play",
                                catalog.projectsRoot(),
                                "pbs",
                                1,
                                ProjectTarget.Game,
                                "src",
                                2,
                                null));
        var titleArena = ProjectSceneFiles.create(project.rootPath(), "Apresentação");
        titleArena.add(null, "prompt", "Start prompt");
        titleArena.add(null, "long", "Navigation instructions for the second controller");
        var oficina = ProjectSceneFiles.create(project.rootPath(), "Oficina");
        oficina.add(null, "bench", "Workbench");
        var windows = new JsonWindowStateStore(temporary.resolve("windows.json"), mapper);
        var runtimes = new JsonRuntimeSettingsStore(temporary.resolve("runtime.json"), mapper);
        try (var h = support.harness(catalog, known, setups, windows, runtimes)) {
            open(h, project);
            var split = selectArenas(h.stage());
            var tree = fx(() -> (TreeView<String>) split.lookup("#arena-hierarchy"));
            await(() -> fx(() -> tree.getRoot().getChildren().size() == 2));
            fx(() -> {
                tree.getSelectionModel().select(tree.getRoot().getChildren().getLast());
                return null;
            });
            await(() -> fx(() -> split.lookup("#arena-entry-mode") instanceof ComboBox<?>));
            await(() -> fx(() -> alignedArenaMarker(tree, "loadedAuto")));
            fx(() -> {
                ((ComboBox<?>) split.lookup("#arena-entry-mode")).getSelectionModel().select(1);
                return null;
            });
            await(() -> !oficina.autoEnter() && fx(() -> !tree.isDisabled()));
            await(() -> fx(() -> alignedArenaMarker(tree, "loadedManual")));
            hierarchyCommand(split, "moveUp");
            await(() ->
                    fx(() ->
                            tree.getRoot().getChildren().getFirst().getValue().equals("Oficina")
                                    && split.lookup("#arena-entry-mode") != null
                                    && split.lookup("#arena-entry-mode").isDisabled()));
            assertFalse(oficina.autoEnter());
            hierarchyCommand(split, "unload");
            await(() ->
                    fx(() ->
                            !tree.isDisabled()
                                    && split.lookup("#arena-entry-mode") != null
                                    && !split.lookup("#arena-entry-mode").isDisabled()));
            fx(() -> {
                tree.getSelectionModel().select(tree.getRoot().getChildren().getLast());
                return null;
            });
            await(() ->
                    fx(() ->
                            split.lookup("#arena-entry-mode") != null
                                    && split.lookup("#arena-entry-mode").isDisabled()));
            fx(() -> {
                split.setDividerPositions(.58, .82);
                tree.getRoot().getChildren().getLast().setExpanded(true);
                return null;
            });
            await(() -> fx(() -> tree.lookup(".arena-icon-object") != null));
            var popup =
                    fx(() -> {
                        var cell = (TreeCell<?>) tree.lookup(".tree-cell:selected");
                        assertEquals("Apresentação", cell.getText());
                        Node star = cell.lookup(".arena-icon-loadedInitial");
                        assertNotNull(star);
                        double right = tree.localToScene(tree.getLayoutBounds()).getMaxX();
                        double gap = right - star.localToScene(star.getBoundsInLocal()).getMaxX();
                        assertTrue(gap >= 0 && gap < 18, "Trailing star gap " + gap);
                        var horizontal =
                                tree.lookupAll(".scroll-bar").stream()
                                        .map(ScrollBar.class::cast)
                                        .filter(bar ->
                                                bar.isVisible()
                                                        && bar.getOrientation()
                                                                == Orientation.HORIZONTAL)
                                        .findFirst()
                                        .orElseThrow();
                        horizontal.setValue(horizontal.getMax());
                        assertEquals(
                                right - gap,
                                star.localToScene(star.getBoundsInLocal()).getMaxX(),
                                1);
                        horizontal.setValue(0);
                        assertTrue(cell.getAccessibleText().contains("Loaded · Initial · Auto"));
                        assertEquals(cell.getAccessibleText(), cell.getTooltip().getText());
                        assertNotNull(tree.lookup(".arena-icon-unloaded"));
                        var menu = openContextMenu(cell);
                        menu.getScene().getRoot().applyCss();
                        for (var item : menu.getItems()) {
                            if (item instanceof SeparatorMenuItem) continue;
                            assertNotNull(item.getGraphic(), item.getText());
                            assertTrue(
                                    item.getGraphic().getBoundsInLocal().getWidth() > 0,
                                    item.getText());
                        }
                        var label = (Label) menu.getScene().lookup("#arena-newArena .label");
                        var objectCell = tree.lookup(".arena-icon-object").getParent();
                        assertTrue(
                                label.getFont().getSize()
                                        > ((TreeCell<?>) objectCell).getFont().getSize());
                        var moveIcon = (Region) menu.getScene().lookup(".arena-icon-moveUp");
                        var moveLabel = (Label) menu.getScene().lookup("#arena-moveUp .label");
                        assertEquals(
                                moveLabel.getTextFill(),
                                moveIcon.getBackground().getFills().getFirst().getFill());
                        return menu;
                    });
            capture(popup, "arena-hierarchy-menu");
            var propertyMenu =
                    fx(() -> {
                        var menuFont =
                                ((Label) popup.getScene().lookup("#arena-newArena .label"))
                                        .getFont()
                                        .getSize();
                        popup.hide();
                        var objectCell =
                                (TreeCell<?>) tree.lookup(".arena-icon-object").getParent();
                        var objectMenu = openContextMenu(objectCell);
                        assertEquals(
                                menuFont,
                                ((Label) objectMenu.getScene().lookup("#arena-newArena .label"))
                                        .getFont()
                                        .getSize(),
                                .01);
                        objectMenu.hide();
                        var copyId = (Button) split.lookup("#inspected-copy-id");
                        assertNotNull(copyId.getTooltip().getText());
                        copyId.fire();
                        assertEquals(
                                copyId.getTooltip().getText(),
                                Clipboard.getSystemClipboard().getString());
                        var field = (TextField) split.lookup("#inspected-name");
                        field.selectAll();
                        var editMenu = openContextMenu(field);
                        for (var item : editMenu.getItems()) {
                            if (item instanceof SeparatorMenuItem) continue;
                            assertEquals(
                                    menuFont,
                                    ((Label)
                                                    editMenu.getScene()
                                                            .lookup("#" + item.getId() + " .label"))
                                            .getFont()
                                            .getSize(),
                                    .01);
                            assertNotNull(((Region) item.getGraphic()).getShape(), item.getText());
                        }
                        assertFalse(
                                editMenu.getItems().stream()
                                        .filter(i -> "arena-copy".equals(i.getId()))
                                        .findFirst()
                                        .orElseThrow()
                                        .isDisable());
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
            assertEquals(
                    List.of("Oficina", "Apresentação"),
                    saved.scenes().stream().map(r -> r.name()).toList());
            assertEquals(Map.of("Oficina", false, "Apresentação", true), saved.selection());
            closeProject(h);
            open(h, project);
            var reopened = selectArenas(h.stage());
            var again = fx(() -> (TreeView<String>) reopened.lookup("#arena-hierarchy"));
            await(() -> fx(() -> again.getRoot().getChildren().size() == 2));
            assertEquals(
                    List.of("Oficina", "Apresentação"),
                    fx(() ->
                            again.getRoot().getChildren().stream()
                                    .map(TreeItem::getValue)
                                    .toList()));
            foreground(h.stage());
            var point = cellCenter(again, "Oficina");
            fx(() -> {
                var mouse = new Robot();
                mouse.mouseMove(point);
                mouse.mouseClick(MouseButton.PRIMARY);
                mouse.mouseClick(MouseButton.PRIMARY);
                return null;
            });
            await(() ->
                    fx(() -> {
                        var row = again.getRoot().getChildren().getFirst();
                        return selectedName(again, "Oficina")
                                && row.isExpanded()
                                && row.getChildren().stream()
                                        .anyMatch(child -> "Workbench".equals(child.getValue()));
                    }));
            assertEquals(
                    List.of(
                            new ScenePlayComposition.Row("Oficina", true),
                            new ScenePlayComposition.Row("Apresentação", true)),
                    ScenePlayCompositionFiles.read(project.rootPath()).scenes());
            assertFalse(oficina.autoEnter());
            hierarchyCommand(reopened, "removeFromPlay");
            await(() -> fx(() -> again.getRoot().getChildren().size() == 1));
            assertTrue(Files.isRegularFile(project.rootPath().resolve("scenes/Oficina.json")));
            fx(() -> {
                h.window().openPreferences();
                return null;
            });
            var preferences = settings();
            fx(() -> {
                ((ComboBox<StudioLanguage>) preferences.getScene().lookup("#language-select"))
                        .setValue(StudioLanguage.PORTUGUESE);
                ((ComboBox<Theme>) preferences.getScene().lookup("#theme-select"))
                        .setValue(Theme.LIGHT);
                return null;
            });
            fire(preferences, "settings-apply");
            await(() -> fx(() -> !preferences.isShowing()));
            var headerPopup =
                    fx(() -> {
                        again.getSelectionModel().select(again.getRoot().getChildren().getFirst());
                        assertTrue(
                                ((TreeCell<?>) again.lookup(".tree-cell:selected"))
                                        .getAccessibleText()
                                        .contains("Carregada · Inicial · Auto"));
                        var menu = (MenuButton) reopened.lookup("#arena-commands");
                        menu.show();
                        for (String id : List.of("arena-unload", "arena-removeFromPlay"))
                            assertTrue(
                                    menu.getItems().stream()
                                            .filter(item -> id.equals(item.getId()))
                                            .findFirst()
                                            .orElseThrow()
                                            .isDisable());
                        var add =
                                menu.getItems().stream()
                                        .filter(Menu.class::isInstance)
                                        .map(Menu.class::cast)
                                        .findFirst()
                                        .orElseThrow();
                        assertNotNull(add.getItems().getFirst().getGraphic());
                        return add.getParentPopup();
                    });
            capture(headerPopup, "arena-hierarchy-menu-light");
            fx(() -> {
                headerPopup.hide();
                return null;
            });
        }
    }

    private static boolean alignedArenaMarker(TreeView<?> tree, String state) {
        var marker = tree.lookup(".arena-icon-" + state);
        var star = tree.lookup(".arena-icon-loadedInitial");
        if (marker == null || star == null) return false;
        double x = marker.localToScene(marker.getBoundsInLocal()).getMaxX();
        double gap = tree.localToScene(tree.getLayoutBounds()).getMaxX() - x;
        return gap >= 0
                && gap < 18
                && Math.abs(star.localToScene(star.getBoundsInLocal()).getMaxX() - x) <= 1;
    }

    private static SplitPane selectPrefabs(Stage stage) throws Exception {
        return fx(() -> {
            var tabs = (TabPane) stage.getScene().lookup("#project-tabs");
            var tab =
                    tabs.getTabs().stream()
                            .filter(t -> "prefabs-tab".equals(t.getId()))
                            .findFirst()
                            .orElseThrow();
            tabs.getSelectionModel().select(tab);
            return (SplitPane) tab.getContent();
        });
    }

    private static boolean selectedName(TreeView<String> tree, String name) {
        var selected = tree.getSelectionModel().getSelectedItem();
        return !tree.isDisabled() && selected != null && name.equals(selected.getValue());
    }

    private static Point2D cellCenter(TreeView<String> tree, String name) throws Exception {
        var point = new AtomicReference<Point2D>();
        await(() ->
                fx(() -> {
                    for (var node : tree.lookupAll(".tree-cell")) {
                        if (!(node instanceof TreeCell<?> cell)
                                || cell.isEmpty()
                                || !cell.isVisible()
                                || !name.equals(cell.getText())) {
                            continue;
                        }
                        var bounds = cell.getBoundsInLocal();
                        if (bounds.getWidth() > 0 && bounds.getHeight() > 0) {
                            var center =
                                    cell.localToScreen(bounds.getCenterX(), bounds.getCenterY());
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
            var item =
                    menu.getItems().stream()
                            .filter(i -> ("arena-" + command).equals(i.getId()))
                            .findFirst()
                            .orElseThrow();
            assertFalse(item.isDisable(), "Hierarchy command disabled: " + command);
            menu.hide();
            item.fire();
            return null;
        });
    }

    private static void createInHierarchy(SplitPane split, String command, String name)
            throws Exception {
        hierarchyCommand(split, command);
        var dialog = chatDialog("arena-new-name");
        fx(() -> {
            ((TextField) dialog.getScene().lookup("#arena-new-name")).setText(name);
            ((Button) ((DialogPane) dialog.getScene().getRoot()).lookupButton(ButtonType.OK))
                    .fire();
            return null;
        });
    }
}
