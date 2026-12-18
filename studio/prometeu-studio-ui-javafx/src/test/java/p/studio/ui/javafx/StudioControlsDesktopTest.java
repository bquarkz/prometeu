package p.studio.ui.javafx;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.*;
import javafx.scene.*;
import javafx.scene.control.*;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.scene.robot.Robot;
import javafx.stage.Stage;
import javafx.util.Duration;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.components.*;
import p.studio.ui.javafx.i18n.StudioLanguage;
import p.studio.ui.javafx.preferences.SettingsStore;
import p.studio.ui.javafx.shell.ExecutionBar;
import p.studio.ui.javafx.window.WindowResources;

/** Real mouse and screen captures: Scene.snapshot alone can conceal a stale screen repaint. */
@Tag("integration")
class StudioControlsDesktopTest {
    static <T> T fx(Callable<T> action) throws Exception {
        var future = new FutureTask<>(action);
        Platform.runLater(future);
        return future.get(15, TimeUnit.SECONDS);
    }

    @BeforeAll
    static void toolkit() throws Exception {
        var ready = new CompletableFuture<Void>();
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            ready.complete(null);
        });
        ready.get(15, TimeUnit.SECONDS);
    }

    @AfterAll
    static void stop() {
        Platform.exit();
    }

    static void pulses() throws Exception {
        var ready = new CountDownLatch(1);
        fx(() -> {
            new AnimationTimer() {
                int n;

                public void handle(long now) {
                    if (++n == 4) {
                        stop();
                        ready.countDown();
                    }
                }
            }.start();
            return null;
        });
        assertTrue(ready.await(5, TimeUnit.SECONDS));
    }

    static WindowResources resources() {
        var initial = PresentationSettings.defaults(Locale.ENGLISH);
        return new WindowResources(
                initial,
                new SettingsStore() {
                    public PresentationSettings load() {
                        return initial;
                    }

                    public void save(PresentationSettings value) {}
                });
    }

    static void write(WritableImage image, String name) throws Exception {
        var buffer =
                new BufferedImage(
                        (int) image.getWidth(),
                        (int) image.getHeight(),
                        BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < buffer.getHeight(); y++)
            for (int x = 0; x < buffer.getWidth(); x++)
                buffer.setRGB(x, y, image.getPixelReader().getArgb(x, y));
        Path file = Path.of(System.getProperty("studio.test.controlsCaptures"), name + ".png");
        Files.createDirectories(file.getParent());
        ImageIO.write(buffer, "png", file.toFile());
    }

    static WritableImage screen(Stage stage) throws Exception {
        return fx(() -> {
            var point = stage.getScene().getRoot().localToScreen(0, 0);
            return new Robot()
                    .getScreenCapture(
                            null,
                            point.getX(),
                            point.getY(),
                            stage.getScene().getWidth(),
                            stage.getScene().getHeight(),
                            true);
        });
    }

    static void awaitWindowPresentation(Stage stage) throws Exception {
        // Pulses alone do not wait for the native window compositor's show transition.
        // Observe stable screen pixels before sending input; never repaint to stabilize them.
        long previous = 0, end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        int stable = 0;
        while (System.nanoTime() < end) {
            pulses();
            var image = screen(stage);
            long hash = 1;
            for (int y = 0; y < image.getHeight(); y++)
                for (int x = 0; x < image.getWidth(); x++)
                    hash = 31 * hash + image.getPixelReader().getArgb(x, y);
            stable = hash == previous ? stable + 1 : 0;
            if (stable == 3) return;
            previous = hash;
        }
        fail("Native window presentation did not settle before mouse input");
    }

    static void click(ButtonBase button) throws Exception {
        fx(() -> {
            var point = button.localToScreen(button.getWidth() / 2, button.getHeight() / 2);
            var robot = new Robot();
            robot.mouseMove(point);
            robot.mousePress(MouseButton.PRIMARY);
            return null;
        });
        pulses();
        fx(() -> {
            new Robot().mouseRelease(MouseButton.PRIMARY);
            return null;
        });
        pulses();
    }

    @Test
    void rightAlignedSlotsStayStableThroughNativeClicksThemesAndTranslations() throws Exception {
        var resources = resources();
        var context = fx(resources::context);
        var play = fx(() -> new StudioButton(context, "play.start", false));
        var pause = fx(() -> new StudioToggle(context, "play.pause"));
        var info = fx(() -> new Label("Ready"));
        var root =
                fx(() -> {
                    play.textProperty().unbind();
                    pause.textProperty().unbind();
                    play.setOnAction(e -> {
                        play.setText(context.text("play.stop"));
                        info.setText("Preparing project — long status must not move the controls");
                    });
                    pause.setOnAction(e ->
                            pause.setText(
                                    context.text(
                                            pause.isSelected() ? "play.resume" : "play.pause")));
                    var brand = new Menu("Prometeu Studio");
                    brand.setGraphic(new StudioIcon());
                    var navigation = new MenuBar(brand, new Menu("Project"));
                    navigation.getStyleClass().add("studio-navigation");
                    var bar = new ExecutionBar(context, navigation, play, pause);
                    var tab = new Tab("Gameplay", new Label("Native tab fixture"));
                    tab.setClosable(false);
                    var tabs = new StudioTabs(tab);
                    var pane = new BorderPane(tabs, new VBox(bar, info), null, null, null);
                    context.attach(pane);
                    return pane;
                });
        var stage =
                fx(() -> {
                    var value = new Stage();
                    value.setAlwaysOnTop(true);
                    value.setScene(new Scene(root, 1200, 460));
                    value.show();
                    return value;
                });
        try {
            awaitWindowPresentation(stage);
            for (Theme theme : Theme.values())
                for (var language : StudioLanguage.values())
                    for (double scale : new double[] {1, 2}) {
                        fx(() -> {
                            context.update(
                                    new PresentationSettings(
                                            theme, language, Typeface.DEPARTURE, scale));
                            play.setText(context.text("play.start"));
                            pause.setSelected(false);
                            pause.setText(context.text("play.pause"));
                            info.setText("Ready");
                            return null;
                        });
                        pulses();
                        Bounds before = fx(() -> play.localToScene(play.getBoundsInLocal())),
                                other = fx(() -> pause.localToScene(pause.getBoundsInLocal()));
                        assertEquals(
                                fx(() -> root.getWidth() - 12),
                                other.getMaxX(),
                                1,
                                "Command pair must stay at the right padding");
                        assertTrue(
                                before.getMinX() > fx(() -> root.getWidth() / 2),
                                "Commands must leave room for navigation on the left");
                        click(play);
                        click(pause);
                        assertEquals(context.text("play.resume"), fx(pause::getText));
                        Bounds after = fx(() -> play.localToScene(play.getBoundsInLocal()));
                        assertEquals(before.getMinX(), after.getMinX(), .1);
                        assertEquals(before.getWidth(), after.getWidth(), .1);
                        Bounds pauseAfter = fx(() -> pause.localToScene(pause.getBoundsInLocal()));
                        assertEquals(other.getMinX(), pauseAfter.getMinX(), .1);
                        assertEquals(other.getWidth(), pauseAfter.getWidth(), .1);
                        fx(() -> {
                            new Robot().mouseMove(root.localToScreen(10, root.getHeight() - 10));
                            return null;
                        });
                        pulses();
                        var observed = screen(stage);
                        String old = fx(root::getStyle);
                        fx(() -> {
                            root.setStyle(old + "-fx-background-color: #41556b;");
                            return null;
                        });
                        pulses();
                        fx(() -> {
                            root.setStyle(old);
                            return null;
                        });
                        pulses();
                        var reference = screen(stage);
                        int changed = 0;
                        for (int y = (int) before.getMinY() - 6; y < before.getMaxY() + 6; y++)
                            for (int x = (int) before.getMinX() - 6; x < other.getMaxX() + 6; x++)
                                if (x >= 0
                                        && y >= 0
                                        && x < observed.getWidth()
                                        && y < observed.getHeight()
                                        && observed.getPixelReader().getArgb(x, y)
                                                != reference.getPixelReader().getArgb(x, y))
                                    changed++;
                        if (changed != 0) {
                            write(observed, "stable-failure-observed");
                            write(reference, "stable-failure-reference");
                        }
                        assertEquals(
                                0,
                                changed,
                                "No stale screen pixels after mouse exit: "
                                        + theme
                                        + " "
                                        + language
                                        + " "
                                        + scale);
                        write(observed, "stable-" + theme + "-" + language + "-" + scale);
                    }
            fx(() -> {
                stage.setWidth(680);
                return null;
            });
            pulses();
            Bounds a = fx(() -> play.localToScene(play.getBoundsInLocal())),
                    b = fx(() -> pause.localToScene(pause.getBoundsInLocal()));
            assertTrue(a.getMinX() >= 0 && b.getMaxX() <= fx(root::getWidth));
            assertEquals(fx(() -> root.getWidth() - 12), b.getMaxX(), 1);
            Bounds navigation =
                    fx(() ->
                            root.lookup(".studio-navigation")
                                    .localToScene(
                                            root.lookup(".studio-navigation").getBoundsInLocal()));
            assertTrue(
                    navigation.getMaxY() <= a.getMinY(),
                    "Narrow large-text windows must put commands on a separate row");
        } finally {
            fx(() -> {
                stage.hide();
                context.close();
                return null;
            });
            resources.close();
        }
    }

    @Test
    void nativeMouseProbeRecordsShiftAndScreenInvalidation() throws Exception {
        var resources = resources();
        var context = fx(resources::context);
        var play = fx(() -> new StudioButton(context, "play.start", false));
        var pause = fx(() -> new StudioToggle(context, "play.pause"));
        var information = fx(() -> new Label("Ready"));
        var originalTooltip =
                fx(() -> {
                    var tooltip = new Tooltip("Play");
                    tooltip.setShowDelay(Duration.millis(60));
                    tooltip.setHideDelay(Duration.millis(100));
                    play.setTooltip(tooltip);
                    return tooltip;
                });
        var root =
                fx(() -> {
                    var flow =
                            new FlowPane(
                                    12, 10, new Label("Prometeu Studio"), play, pause, information);
                    flow.setAlignment(Pos.CENTER);
                    flow.setPadding(new Insets(40));
                    var box = new BorderPane(flow);
                    context.attach(box);
                    return box;
                });
        var stage =
                fx(() -> {
                    var value = new Stage();
                    value.setAlwaysOnTop(true);
                    value.setScene(new Scene(root, 1000, 280));
                    value.show();
                    value.toFront();
                    return value;
                });
        try {
            fx(() -> {
                play.textProperty().unbind();
                play.setOnAction(e -> {
                    play.setText("Stop");
                    information.setText("Preparing the project and native resources");
                    play.setTooltip(new Tooltip("Stop"));
                });
                return null;
            });
            pulses();
            Bounds before = fx(() -> play.localToScene(play.getBoundsInLocal()));
            fx(() -> {
                var p = play.localToScreen(play.getWidth() / 2, play.getHeight() / 2);
                new Robot().mouseMove(p);
                return null;
            });
            Thread.sleep(180);
            pulses();
            boolean tooltipBefore = fx(originalTooltip::isShowing);
            write(screen(stage), "probe-hover");
            fx(() -> {
                var p = play.localToScreen(play.getWidth() / 2, play.getHeight() / 2);
                var robot = new Robot();
                robot.mouseMove(p);
                robot.mousePress(MouseButton.PRIMARY);
                return null;
            });
            pulses();
            write(screen(stage), "probe-pressed");
            fx(() -> {
                new Robot().mouseRelease(MouseButton.PRIMARY);
                return null;
            });
            pulses();
            Bounds after = fx(() -> play.localToScene(play.getBoundsInLocal()));
            write(screen(stage), "probe-released");
            fx(() -> {
                new Robot().mouseMove(root.localToScreen(10, root.getHeight() - 10));
                return null;
            });
            pulses();
            var observed = screen(stage);
            write(observed, "probe-exit");
            String old = fx(root::getStyle);
            // Reference image only: request one whole-background repaint to detect stale pixels.
            fx(() -> {
                root.setStyle(old + "-fx-background-color: #41556b;");
                return null;
            });
            pulses();
            fx(() -> {
                root.setStyle(old);
                return null;
            });
            pulses();
            var reference = screen(stage);
            write(reference, "probe-repaint-reference");
            int changed = 0;
            for (int y = Math.max(0, (int) before.getMinY() - 8);
                    y < Math.min(observed.getHeight(), before.getMaxY() + 8);
                    y++)
                for (int x = Math.max(0, (int) before.getMinX() - 8);
                        x < Math.min(observed.getWidth(), before.getMaxX() + 8);
                        x++)
                    if (observed.getPixelReader().getArgb(x, y)
                            != reference.getPixelReader().getArgb(x, y)) changed++;
            String facts =
                    "before="
                            + before
                            + "\nafter="
                            + after
                            + "\nchangedPixelsAfterFullRepaint="
                            + changed
                            + "\ntooltipBefore="
                            + tooltipBefore
                            + "\nretiredTooltipAfterExit="
                            + fx(originalTooltip::isShowing)
                            + "\n";
            System.out.println(facts);
            Files.writeString(
                    Path.of(System.getProperty("studio.test.controlsCaptures"), "probe.txt"),
                    facts);
            assertEquals("Stop", fx(play::getText), "Native mouse release must invoke the button");
        } finally {
            fx(() -> {
                stage.hide();
                context.close();
                return null;
            });
            resources.close();
        }
    }
}
