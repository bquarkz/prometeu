package p.studio.ui.javafx.arenas;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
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
import javafx.scene.control.DialogPane;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
}
