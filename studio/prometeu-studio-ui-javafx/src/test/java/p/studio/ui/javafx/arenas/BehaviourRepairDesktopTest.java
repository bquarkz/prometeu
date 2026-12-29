package p.studio.ui.javafx.arenas;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.ArenaBehaviourProvider.Schema;
import p.studio.api.project.EditorScene.PropertyKey;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.FontResources;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.i18n.Messages;

@Tag("integration")
class BehaviourRepairDesktopTest {
    @TempDir Path project;

    @BeforeAll
    static void start() throws Exception {
        var ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        assertTrue(ready.await(15, TimeUnit.SECONDS));
        Platform.setImplicitExit(false);
    }

    @AfterAll
    static void stop() {
        Platform.exit();
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var future = new FutureTask<>(action);
        Platform.runLater(future);
        return future.get(15, TimeUnit.SECONDS);
    }

    @Test
    void behaviourContextMenuOpensItsSource() throws Exception {
        var path = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        Files.writeString(
                path,
                "{\"gameObjects\":[{\"id\":\"a\",\"name\":\"A\",\"behaviours\":[\"Motor\"]}]}");
        var document = ProjectSceneFiles.list(project).getFirst();
        var object = document.load().getFirst();
        var opened = new AtomicReference<String>();
        var stage =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var inspector =
                            new GameObjectInspector(
                                    context,
                                    context::child,
                                    Runnable::run,
                                    failure -> fail(failure),
                                    false);
                    inspector.onOpenBehaviourSource(
                            (module, type) -> opened.set(module + "/" + type));
                    inspector.show(
                            object,
                            "Lab",
                            null,
                            document,
                            List.of(object),
                            Map.of(
                                    "Motor",
                                    new Schema("MotorDef", Map.of(), Map.of(), "", "@game:actors")),
                            operation -> operation.get());
                    var window = new Stage();
                    window.setScene(new Scene(inspector, 500, 700));
                    window.show();
                    return window;
                });
        try {
            fx(() -> {
                var row = stage.getScene().lookup("#behaviour-header-Motor");
                assertNotNull(row);
                var point = row.localToScreen(10, 10);
                row.fireEvent(
                        new ContextMenuEvent(
                                ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                                10,
                                10,
                                point.getX(),
                                point.getY(),
                                false,
                                null));
                var menu =
                        Window.getWindows().stream()
                                .filter(ContextMenu.class::isInstance)
                                .map(ContextMenu.class::cast)
                                .filter(Window::isShowing)
                                .findFirst()
                                .orElseThrow();
                var item =
                        menu.getItems().stream()
                                .filter(value ->
                                        "behaviour-source-menu-Motor".equals(value.getId()))
                                .findFirst()
                                .orElseThrow();
                assertFalse(item.isDisable());
                assertTrue(item.getStyleClass().contains("arena-action"));
                assertTrue(item.getStyle().contains("-fx-font-size: 22.0px"));
                assertNotNull(item.getGraphic());
                item.fire();
                assertEquals("@game:actors/Motor", opened.get());
                menu.hide();
                return null;
            });
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }

    @Test
    void explicitRepairPreservesStoredValueUntilConfirmed() throws Exception {
        var schemas = Files.createDirectories(project.resolve("behaviours"));
        Files.writeString(
                schemas.resolve("Motor.json"),
                """
                {"fields":[{"id":"power","type":"int","min":0,"default":3}]}
                """);
        var path = Files.createDirectories(project.resolve("scenes")).resolve("Lab.json");
        Files.writeString(
                path,
                """
                {"gameObjects":[{"id":"a","name":"A","behaviours":["Motor"],
                "behaviourProperties":{"Motor":{"power":"old"}}}]}
                """);
        var document = ProjectSceneFiles.list(project).getFirst();
        var object = document.load().getFirst();
        var error = new AtomicReference<Throwable>();
        var stage =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var inspector =
                            new GameObjectInspector(
                                    context, context::child, Runnable::run, error::set, false);
                    inspector.show(
                            object,
                            "Lab",
                            null,
                            document,
                            List.of(object),
                            document.behaviourCatalog(),
                            operation -> operation.get());
                    var window = new Stage();
                    window.setScene(new Scene(inspector, 500, 700));
                    window.show();
                    return window;
                });
        try {
            fx(() -> {
                var button = (Button) stage.getScene().lookup("#repair-Motor-power-source");
                assertNotNull(button);
                Platform.runLater(() -> {
                    var pane =
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .map(Scene::getRoot)
                                    .filter(DialogPane.class::isInstance)
                                    .map(DialogPane.class::cast)
                                    .findFirst()
                                    .orElseThrow();
                    ((TextField) pane.lookup(".text-field")).setText("4");
                    var cancel =
                            pane.getButtonTypes().stream()
                                    .filter(type ->
                                            type.getButtonData()
                                                    == ButtonBar.ButtonData.CANCEL_CLOSE)
                                    .findFirst()
                                    .orElseThrow();
                    ((Button) pane.lookupButton(cancel)).fire();
                });
                button.fire();
                assertEquals("\"old\"", document.load().getFirst().issues().getFirst().savedJson());
                Platform.runLater(() -> {
                    var pane =
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .map(Scene::getRoot)
                                    .filter(DialogPane.class::isInstance)
                                    .map(DialogPane.class::cast)
                                    .findFirst()
                                    .orElseThrow();
                    var field = (TextField) pane.lookup(".text-field");
                    field.setText("4");
                    var confirm =
                            pane.getButtonTypes().stream()
                                    .filter(type ->
                                            type.getButtonData() == ButtonBar.ButtonData.OK_DONE)
                                    .findFirst()
                                    .orElseThrow();
                    ((Button) pane.lookupButton(confirm)).fire();
                });
                button.fire();
                return null;
            });
            assertNull(error.get());
            assertTrue(document.load().getFirst().issues().isEmpty());
            assertEquals(
                    4,
                    document.load()
                            .getFirst()
                            .properties()
                            .get(new PropertyKey("Motor", "power"))
                            .value());
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }

    @Test
    void previewKeepsItsSpaceWhenTheInspectorIsReadOnlyAndResized() throws Exception {
        var stage =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var image = new ImageView();
                    image.setPreserveRatio(true);
                    image.setSmooth(false);
                    var preview = GameObjectInspector.spritePreviewButton(image, "");
                    preview.setId("preview");
                    var before = new Label("Priority");
                    before.setId("before");
                    var after = new Label("Pivot");
                    after.setId("after");
                    var fields = new VBox(6, before, new StackPane(preview), after);
                    fields.setDisable(true);
                    context.attach(fields);
                    var window = new Stage();
                    window.setScene(new Scene(fields, 400, 400));
                    window.show();
                    return window;
                });
        try {
            fx(() -> {
                var button = (Button) stage.getScene().lookup("#preview");
                ((ImageView) button.getGraphic()).setImage(new WritableImage(32, 32));
                return null;
            });
            for (double width : new double[] {400, 150, 320}) {
                fx(() -> {
                    stage.setWidth(width);
                    return null;
                });
                Thread.sleep(100);
                fx(() -> {
                    var root = stage.getScene().getRoot();
                    root.applyCss();
                    root.layout();
                    var button = (Button) stage.getScene().lookup("#preview");
                    var image = (ImageView) button.getGraphic();
                    var before = stage.getScene().lookup("#before");
                    var after = stage.getScene().lookup("#after");
                    var bounds = button.localToScene(button.getBoundsInLocal());
                    var pixels = image.localToScene(image.getBoundsInLocal());
                    assertTrue(button.isDisabled());
                    assertTrue(bounds.getHeight() > 0);
                    assertTrue(pixels.getMinY() >= bounds.getMinY() - 0.1);
                    assertTrue(pixels.getMaxY() <= bounds.getMaxY() + 0.1);
                    assertTrue(pixels.getMinX() >= bounds.getMinX() - 0.1);
                    assertTrue(pixels.getMaxX() <= bounds.getMaxX() + 0.1);
                    assertTrue(
                            before.localToScene(before.getBoundsInLocal()).getMaxY()
                                    <= bounds.getMinY());
                    assertTrue(
                            after.localToScene(after.getBoundsInLocal()).getMinY()
                                    >= bounds.getMaxY());
                    return null;
                });
            }
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }
}
