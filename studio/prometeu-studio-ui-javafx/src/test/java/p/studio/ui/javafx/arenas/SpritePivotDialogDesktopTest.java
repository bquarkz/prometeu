package p.studio.ui.javafx.arenas;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.event.EventType;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.*;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.VBox;
import javafx.scene.paint.ImagePattern;
import javafx.scene.shape.Rectangle;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.i18n.Messages;

@Tag("integration")
class SpritePivotDialogDesktopTest {
    private static FontResources fonts;
    private static Messages messages;

    @BeforeAll
    static void start() throws Exception {
        var ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        assertTrue(ready.await(15, TimeUnit.SECONDS));
        Platform.setImplicitExit(false);
        fonts = fx(() -> FontResources.load(message -> fail(message)));
        messages = Messages.load(message -> fail(message));
    }

    @AfterAll
    static void stop() throws Exception {
        fx(() -> {
            List.copyOf(Window.getWindows()).forEach(Window::hide);
            return null;
        });
        Platform.exit();
    }

    @Test
    void viewportSupportsTransparentSmallAndTallSpritesWithStableSizeAndDragging()
            throws Exception {
        var rootContext =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                messages,
                                fonts,
                                ignored -> {}));
        var owner =
                fx(() -> {
                    var stage = new Stage();
                    stage.setScene(new Scene(new VBox(), 640, 480));
                    stage.show();
                    return stage;
                });
        var images = new int[][] {{16, 16}, {64, 256}};
        double[] previousSize = null;
        try {
            for (var theme : List.of(Theme.DARK, Theme.LIGHT)) {
                fx(() -> {
                    rootContext.update(rootContext.settings().withTheme(theme));
                    return null;
                });
                for (var size : images) {
                    var image = new WritableImage(size[0], size[1]);
                    for (int i = 0; i < Math.min(size[0], size[1]); i++)
                        image.getPixelWriter().setArgb(i, i, 0xff4ed2d8);
                    var result = new AtomicReference<Optional<SpritePivotDialog.Pixel>>();
                    Platform.runLater(() ->
                            result.set(
                                    SpritePivotDialog.show(
                                            owner,
                                            rootContext.child(),
                                            image,
                                            size[0],
                                            size[1],
                                            0,
                                            0)));
                    var pane = awaitDialog();
                    await(() ->
                            fx(() ->
                                    pane.getWidth() > 0
                                            && pane.lookup("#sprite-pivot-image") != null));
                    await(() ->
                            fx(() ->
                                    size[1] == 16
                                            ? ((Slider) pane.lookup("#sprite-pivot-zoom"))
                                                            .getValue()
                                                    == 16
                                            : ((Slider) pane.lookup("#sprite-pivot-zoom"))
                                                            .getValue()
                                                    < 4));
                    if (size[1] == 16)
                        await(() ->
                                fx(() -> {
                                    var view = (Canvas) pane.lookup("#sprite-pivot-image");
                                    var scroll = (ScrollPane) pane.lookup("#sprite-pivot-scroll");
                                    var imageBounds = view.localToScene(view.getBoundsInLocal());
                                    var viewport = scroll.localToScene(scroll.getBoundsInLocal());
                                    return Math.abs(
                                                            viewport.getCenterX()
                                                                    - imageBounds.getCenterX())
                                                    < 3
                                            && Math.abs(
                                                            viewport.getCenterY()
                                                                    - imageBounds.getCenterY())
                                                    < 3;
                                }));
                    var actual =
                            fx(() ->
                                    new double[] {
                                        pane.getScene().getWindow().getWidth(),
                                        pane.getScene().getWindow().getHeight()
                                    });
                    var bounds =
                            fx(() ->
                                    Screen.getScreensForRectangle(
                                                    owner.getX(),
                                                    owner.getY(),
                                                    owner.getWidth(),
                                                    owner.getHeight())
                                            .stream()
                                            .findFirst()
                                            .orElse(Screen.getPrimary())
                                            .getVisualBounds());
                    assertEquals(Math.min(840, bounds.getWidth()), actual[0], 1);
                    assertEquals(Math.min(620, bounds.getHeight()), actual[1], 1);
                    if (previousSize != null) {
                        assertEquals(previousSize[0], actual[0], 1);
                        assertEquals(previousSize[1], actual[1], 1);
                    }
                    previousSize = actual;
                    fx(() -> {
                        assertTrue(pane.getStyleClass().contains("studio-root"));
                        assertTrue(
                                pane.getStylesheets().stream()
                                        .anyMatch(css ->
                                                css.endsWith(
                                                        theme.dark() ? "dark.css" : "light.css")));
                        var checker = (Rectangle) pane.lookup("#sprite-pivot-checkerboard");
                        var tile = ((ImagePattern) checker.getFill()).getImage().getPixelReader();
                        assertNotEquals(tile.getArgb(0, 0), tile.getArgb(8, 0));
                        var scroll = (ScrollPane) pane.lookup("#sprite-pivot-scroll");
                        var top =
                                pane.lookup("#sprite-pivot-topLeft")
                                        .localToScene(
                                                pane.lookup("#sprite-pivot-topLeft")
                                                        .getBoundsInLocal());
                        var bottom =
                                pane.lookup("#sprite-pivot-bottomRight")
                                        .localToScene(
                                                pane.lookup("#sprite-pivot-bottomRight")
                                                        .getBoundsInLocal());
                        var viewport = scroll.localToScene(scroll.getBoundsInLocal());
                        assertTrue(top.getMaxY() <= viewport.getMinY());
                        assertTrue(bottom.getMinY() >= viewport.getMaxY());
                        if (size[1] == 16) {
                            var view = (Canvas) pane.lookup("#sprite-pivot-image");
                            var imageBounds = view.localToScene(view.getBoundsInLocal());
                            assertEquals(viewport.getCenterX(), imageBounds.getCenterX(), 3);
                            assertEquals(viewport.getCenterY(), imageBounds.getCenterY(), 3);
                        }
                        var view = (Canvas) pane.lookup("#sprite-pivot-image");
                        assertTrue(
                                view.getBoundsInLocal().getWidth()
                                        <= scroll.getViewportBounds().getWidth());
                        assertTrue(
                                view.getBoundsInLocal().getHeight()
                                        <= scroll.getViewportBounds().getHeight());
                        return null;
                    });
                    var capture = Path.of(System.getProperty("studio.ui.captureDir"));
                    Files.createDirectories(capture);
                    var snapshot = fx(() -> pane.snapshot(null, null));
                    ImageIO.write(
                            SwingFXUtils.fromFXImage(snapshot, null),
                            "png",
                            capture.resolve(
                                            "pivot-"
                                                    + theme.name().toLowerCase()
                                                    + "-"
                                                    + size[1]
                                                    + ".png")
                                    .toFile());
                    fx(() -> {
                        ((Slider) pane.lookup("#sprite-pivot-zoom")).setValue(8);
                        return null;
                    });
                    fx(() -> {
                        var scroll = (ScrollPane) pane.lookup("#sprite-pivot-scroll");
                        scroll.setVvalue(.4);
                        double before = scroll.getVvalue();
                        var view = (Canvas) pane.lookup("#sprite-pivot-image");
                        view.getOnMousePressed().handle(mouse(MouseEvent.MOUSE_PRESSED, 8.5, 16.5));
                        assertTrue(
                                ((Label) pane.lookup("#sprite-pivot-position"))
                                        .getText()
                                        .contains("(1, 2)"));
                        view.getOnMouseDragged()
                                .handle(mouse(MouseEvent.MOUSE_DRAGGED, 31.5, 40.5));
                        assertTrue(
                                ((Label) pane.lookup("#sprite-pivot-position"))
                                        .getText()
                                        .contains("(3, 5)"));
                        assertEquals(
                                before,
                                scroll.getVvalue(),
                                0.001,
                                "Dragging should not move the viewport");
                        ((Button) pane.lookup("#sprite-pivot-bottomRight")).fire();
                        assertTrue(
                                ((Label) pane.lookup("#sprite-pivot-position"))
                                        .getText()
                                        .contains(
                                                "(" + (size[0] - 1) + ", " + (size[1] - 1) + ")"));
                        ((Button)
                                        pane.lookupButton(
                                                size[1] == 16 ? ButtonType.CANCEL : ButtonType.OK))
                                .fire();
                        return null;
                    });
                    await(() -> result.get() != null);
                    if (size[1] == 16) assertTrue(result.get().isEmpty());
                    else
                        assertEquals(
                                new SpritePivotDialog.Pixel(63, 255), result.get().orElseThrow());
                }
            }
        } finally {
            fx(() -> {
                owner.hide();
                rootContext.close();
                return null;
            });
        }
    }

    private static MouseEvent mouse(EventType<MouseEvent> type, double x, double y) {
        return new MouseEvent(
                type,
                x,
                y,
                x,
                y,
                MouseButton.PRIMARY,
                1,
                false,
                false,
                false,
                false,
                true,
                false,
                false,
                false,
                false,
                true,
                null);
    }

    private static DialogPane awaitDialog() throws Exception {
        var result = new AtomicReference<DialogPane>();
        await(() ->
                fx(() -> {
                    result.set(
                            Window.getWindows().stream()
                                    .filter(Window::isShowing)
                                    .map(Window::getScene)
                                    .filter(Objects::nonNull)
                                    .map(scene -> scene.lookup("#sprite-pivot-dialog"))
                                    .filter(DialogPane.class::isInstance)
                                    .map(DialogPane.class::cast)
                                    .findFirst()
                                    .orElse(null));
                    return result.get() != null;
                }));
        return result.get();
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            if (condition.call()) return;
            Thread.sleep(20);
        }
        fail("Desktop condition timed out");
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }
}
