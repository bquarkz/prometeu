package p.studio.ui.javafx.play;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import javafx.application.Platform;
import javafx.beans.property.SimpleObjectProperty;
import javafx.event.EventType;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.execution.*;
import p.studio.api.operation.OperationHandle;
import p.studio.api.runtime.RuntimeLogEntry;
import p.studio.core.execution.DefaultExecutionSession;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.FontResources;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.i18n.Messages;
import p.studio.ui.javafx.i18n.StudioLanguage;

/** JavaFX playback and execution console component behavior. */
@Tag("integration")
class PlayComponentsDesktopTest {
    @TempDir Path temporary;

    static <T> T fx(Callable<T> action) throws Exception {
        var future = new CompletableFuture<T>();
        Platform.runLater(() -> {
            try {
                future.complete(action.call());
            } catch (Throwable f) {
                future.completeExceptionally(f);
            }
        });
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
    static void stopToolkit() {
        Platform.exit();
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < end) {
            if (condition.call()) return;
            Thread.sleep(20);
        }
        fail("Desktop condition timed out");
    }

    private static void await(BooleanSupplier condition, Supplier<String> failure)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        }
        fail(failure.get());
    }

    static void capture(Stage stage, String name) throws Exception {
        fx(() -> {
            writeCapture(readImage(stage.getScene().snapshot(null)), name);
            return null;
        });
    }

    private static BufferedImage readImage(Image image) {
        var output =
                new BufferedImage(
                        (int) image.getWidth(),
                        (int) image.getHeight(),
                        BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < output.getHeight(); y++)
            for (int x = 0; x < output.getWidth(); x++)
                output.setRGB(x, y, image.getPixelReader().getArgb(x, y));
        return output;
    }

    private static void writeCapture(BufferedImage image, String name) throws IOException {
        Path file = Path.of("build/studio-play-qualification", name);
        Files.createDirectories(file.getParent());
        ImageIO.write(image, "png", file.toFile());
    }

    @Test
    void viewportFitsAndInvertsManualScaleWithoutClampingOutsideTouches() throws Exception {
        var input = new AtomicReference<>(ExecutionInput.NEUTRAL);
        byte[] pixels = new byte[4 * 2 * 4];
        for (int i = 0; i < pixels.length; i += 4) {
            pixels[i + 2] = (byte) 255;
            pixels[i + 3] = (byte) 255;
        }
        var frame = new AtomicReference<>(new ExecutionFrame(4, 2, 1, 1, pixels, () -> {}));
        ExecutionController controller =
                new ExecutionController() {
                    public OperationHandle<ExecutionSnapshot> play() {
                        throw new UnsupportedOperationException();
                    }

                    public void stop() {}

                    public void close() {}

                    public ExecutionFrame acquireLatestFrame() {
                        return frame.getAndSet(null);
                    }

                    public void input(ExecutionInput value) {
                        input.set(value);
                    }
                };
        var viewport =
                fx(() -> new PlaybackViewport(() -> controller, () -> ExecutionState.RUNNING));
        Stage stage =
                fx(() -> {
                    var s = new Stage();
                    s.setScene(new Scene(viewport, 500, 300));
                    s.show();
                    return s;
                });
        try {
            await(
                    () -> {
                        try {
                            return fx(() -> viewport.paintedFrames() == 1);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    },
                    () -> "Frame was not painted");
            fx(() -> {
                assertFalse(viewport.manual());
                ImageView auto = (ImageView) stage.getScene().lookup("#game-image");
                assertTrue(
                        auto.getFitWidth() > 16, "Auto fit must enlarge to the available surface");
                viewport.setManual(true);
                viewport.setScale(1.5);
                stage.getScene().getRoot().applyCss();
                stage.getScene().getRoot().layout();
                assertEquals(6, auto.getFitWidth());
                pointer(auto, MouseEvent.MOUSE_PRESSED, 3.1, 1.6);
                assertEquals(new ExecutionInput(4096, 2, 1), input.get());
                pointer(auto, MouseEvent.MOUSE_RELEASED, 30, 30);
                assertEquals(0, input.get().buttons());
                viewport.setScale(4);
                stage.getScene().getRoot().layout();
                ImageView image = (ImageView) stage.getScene().lookup("#game-image");
                assertEquals(0xffff0000, image.getImage().getPixelReader().getArgb(1, 1));
                assertEquals(16, image.getFitWidth());
                pointer(image, MouseEvent.MOUSE_PRESSED, 6, 6);
                assertEquals(new ExecutionInput(4096, 1, 1), input.get());
                pointer(image, MouseEvent.MOUSE_DRAGGED, -1, 6);
                assertEquals(0, input.get().buttons());
                assertEquals(-1, input.get().touchX());
                pointer(image, MouseEvent.MOUSE_DRAGGED, 6, 6);
                assertEquals(0, input.get().buttons(), "Reentry while held must not recapture");
                pointer(image, MouseEvent.MOUSE_PRESSED, 14, 6);
                assertEquals(new ExecutionInput(4096, 3, 1), input.get());
                pointer(image, MouseEvent.MOUSE_RELEASED, 30, 30);
                assertEquals(0, input.get().buttons());
                var surface = stage.getScene().lookup("#game-surface");
                surface.fireEvent(
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "a",
                                "a",
                                KeyCode.A,
                                false,
                                false,
                                false,
                                false));
                assertEquals(16, input.get().buttons());
                viewport.neutralize();
                assertEquals(0, input.get().buttons());
                viewport.setManual(false);
                assertTrue(viewport.scale() > 4);
                return null;
            });
        } finally {
            fx(() -> {
                viewport.close();
                stage.hide();
                return null;
            });
        }
    }

    @Test
    void timingBarDisplaysWindowSummaryAndUnavailableStates() throws Exception {
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                Messages.load(message -> fail(message)),
                                FontResources.load(message -> fail(message)),
                                settings -> {}));
        var timing = new SimpleObjectProperty<GameplayTimingSummary>();
        var bar = fx(() -> new GameplayTimingBar(context, timing));
        var stage =
                fx(() -> {
                    var value = new Stage();
                    context.attach(bar);
                    value.setScene(new Scene(bar, 900, 160));
                    value.show();
                    return value;
                });
        try {
            fx(() -> {
                timing.set(
                        new GameplayTimingSummary(
                                10_000_000,
                                2_000_000,
                                3_000_000,
                                14_000_000,
                                5,
                                new GameplayTimingSummary.Audio(1_000_000, 10_000_000, 50, 2, 4)));
                bar.applyCss();
                bar.layout();
                var labels =
                        bar.lookupAll(".label").stream().map(n -> ((Label) n).getText()).toList();
                assertTrue(labels.contains("Frame mean 10.000 ms · peak 14.000 ms"));
                assertTrue(
                        labels.stream()
                                .anyMatch(text ->
                                        text.startsWith("Command preparation 20.00% · 2.000 ms")));
                assertTrue(
                        labels.stream()
                                .anyMatch(text -> text.startsWith("Blit 30.00% · 3.000 ms")));
                assertTrue(
                        labels.stream()
                                .anyMatch(text -> text.startsWith("Remaining 50.00% · 5.000 ms")));
                var track = (Pane) bar.getChildren().get(1);
                assertEquals(
                        .2,
                        track.getChildren().get(0).getBoundsInParent().getWidth()
                                / track.getWidth(),
                        .001);
                assertEquals(
                        .3,
                        track.getChildren().get(1).getBoundsInParent().getWidth()
                                / track.getWidth(),
                        .001);
                assertEquals(
                        .5,
                        track.getChildren().get(2).getBoundsInParent().getWidth()
                                / track.getWidth(),
                        .001);
                assertTrue(
                        ((Label) bar.lookup("#gameplay-audio-timing"))
                                .getText()
                                .contains("10.00% of frame"));
                context.update(context.settings().withLanguage(StudioLanguage.PORTUGUESE));
                assertTrue(
                        bar.lookupAll(".label").stream()
                                .map(n -> ((Label) n).getText())
                                .anyMatch(text ->
                                        text.startsWith("Média do quadro")
                                                && text.contains("pico")));
                timing.set(
                        new GameplayTimingSummary(
                                10_000_000, 2_000_000, 3_000_000, 14_000_000, 5, null));
                assertEquals(
                        "Medição de som indisponível",
                        ((Label) bar.lookup("#gameplay-audio-timing")).getText());
                timing.set(null);
                assertFalse(track.isVisible());
                assertTrue(
                        bar.lookupAll(".label").stream()
                                .map(n -> ((Label) n).getText())
                                .anyMatch(text -> text.equals("Tempo do quadro indisponível")));
                return null;
            });
        } finally {
            fx(() -> {
                stage.hide();
                context.close();
                return null;
            });
        }
    }

    @Test
    void structuredConsoleFiltersAndKeepsSelectionWhileEventsArrive() throws Exception {
        var session = new DefaultExecutionSession();
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                Messages.load(message -> fail(message)),
                                FontResources.load(message -> fail(message)),
                                settings -> {}));
        var console = fx(() -> new ExecutionLogConsole(context, session, Runnable::run));
        var stage =
                fx(() -> {
                    var value = new Stage();
                    context.attach(console);
                    value.setScene(new Scene(console, 1200, 650));
                    value.show();
                    return value;
                });
        try {
            for (int i = 1; i <= 12; i++) consoleEvent(session, i, false);
            consoleEvent(session, 13, true);
            fx(() -> {
                console.refresh();
                var table = (TableView<?>) console.lookup("#execution-log-table");
                assertEquals(
                        List.of("Received", "Level", "Origin", "Event name", "Count", "Message"),
                        table.getColumns().stream().map(TableColumn::getText).toList());
                assertEquals(13, table.getItems().size());
                assertNull(console.lookup("#execution-log-details"));
                table.getSelectionModel().select(12);
                console.applyCss();
                console.layout();
                assertTrue(
                        ((TextArea) console.lookup("#execution-log-details"))
                                .getText()
                                .contains("commit\nsecond line"));
                ((Button) console.lookup("#execution-log-copy")).fire();
                assertTrue(
                        Clipboard.getSystemClipboard()
                                .getString()
                                .contains("stage (string): commit"));
                return null;
            });
            consoleEvent(session, 14, false);
            Thread.sleep(120);
            fx(() -> {
                console.refresh();
                var table = (TableView<?>) console.lookup("#execution-log-table");
                assertEquals(14, table.getItems().size());
                assertEquals(12, table.getSelectionModel().getSelectedIndex());
                ((TextField) console.lookup("#execution-log-property")).setText("stage");
                ((TextField) console.lookup("#execution-log-value")).setText("commit");
                console.refresh();
                assertEquals(1, table.getItems().size());
                assertTrue(console.text().contains("beacon.room.bank_load_failed"));
                return null;
            });
            capture(stage, "structured-console-property-filter.png");
            fx(() -> {
                ((TextField) console.lookup("#execution-log-property")).clear();
                ((TextField) console.lookup("#execution-log-value")).clear();
                ((TextField) console.lookup("#execution-log-name"))
                        .setText("beacon.room.bank_load_failed");
                console.refresh();
                assertEquals(
                        1,
                        ((TableView<?>) console.lookup("#execution-log-table")).getItems().size());
                return null;
            });
            assertEquals(
                    14,
                    session.queryLogs(ExecutionLogQuery.all()).entries().size(),
                    "Filtering must preserve original records");
            session.beginPreparationCycle();
            for (int i = 1; i <= 12; i++) consoleEvent(session, i, false);
            consoleEvent(session, 13, true);
            Thread.sleep(120);
            fx(() -> {
                console.refresh();
                var table = (TableView<?>) console.lookup("#execution-log-table");
                assertEquals(1, table.getItems().size());
                assertTrue(
                        table.getSelectionModel().isEmpty(),
                        "A reused local sequence belongs to the new attempt");
                assertNull(console.lookup("#execution-log-details"));
                return null;
            });
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            session.close();
        }
    }

    @Test
    void structuredConsoleSavesUserColumnResizesAndMessageFillsRemainingWidth() throws Exception {
        var session = new DefaultExecutionSession();
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                Messages.load(message -> fail(message)),
                                FontResources.load(message -> fail(message)),
                                settings -> {}));
        var console = fx(() -> new ExecutionLogConsole(context, session, Runnable::run));
        var saved = new AtomicReference<List<Double>>();
        fx(() -> {
            console.configureColumnWidths(List.of(140d, 70d, 90d, 210d, 55d), saved::set);
            return null;
        });
        var stage =
                fx(() -> {
                    var value = new Stage();
                    context.attach(console);
                    value.setScene(new Scene(console, 1200, 650));
                    value.show();
                    value.toFront();
                    value.requestFocus();
                    return value;
                });
        try {
            await(() -> fx(() -> console.lookup("#execution-log-table .column-header") != null));
            var table = fx(() -> (TableView<?>) console.lookup("#execution-log-table"));
            double previous = fx(() -> table.getColumns().getFirst().getWidth());
            double messageBefore = fx(() -> table.getColumns().getLast().getWidth());
            fx(() -> {
                assertTrue(
                        ((TableView) table)
                                .resizeColumn((TableColumn) table.getColumns().getFirst(), 30));
                return null;
            });
            await(() -> saved.get() != null);
            assertTrue(
                    saved.get().getFirst() > previous + 10, "The dragged column should be saved");
            assertTrue(
                    fx(() -> table.getColumns().getLast().getWidth()) < messageBefore - 10,
                    "Message absorbs the resized width");
            for (int i = 1; i < 5; i++) {
                final int index = i;
                double width = fx(() -> table.getColumns().get(index).getWidth());
                fx(() -> {
                    assertTrue(
                            ((TableView) table)
                                    .resizeColumn((TableColumn) table.getColumns().get(index), 10));
                    return null;
                });
                assertTrue(fx(() -> table.getColumns().get(index).getWidth()) > width + 5);
            }
            double messageWidth = fx(() -> table.getColumns().getLast().getWidth());
            fx(() -> {
                assertTrue(
                        ((TableView) table)
                                .resizeColumn((TableColumn) table.getColumns().getLast(), 10));
                return null;
            });
            assertTrue(fx(() -> table.getColumns().getLast().getWidth()) > messageWidth + 5);
            fx(() -> null);
            await(() -> saved.get() != null && saved.get().get(4) < 65);
            var remembered = saved.get();
            saved.set(null);
            double messageAfter = fx(() -> table.getColumns().getLast().getWidth());
            fx(() -> {
                stage.setWidth(stage.getWidth() + 150);
                return null;
            });
            try {
                await(() -> fx(() -> table.getColumns().getLast().getWidth() > messageAfter + 100));
            } catch (AssertionError failure) {
                System.err.println(
                        "COLUMN RESIZE "
                                + fx(() ->
                                        "before="
                                                + messageAfter
                                                + " after="
                                                + table.getColumns().getLast().getWidth()
                                                + " table="
                                                + table.getWidth()
                                                + " stage="
                                                + stage.getWidth()
                                                + " columns="
                                                + table.getColumns().stream()
                                                        .map(TableColumn::getWidth)
                                                        .toList()));
                throw failure;
            }
            assertNull(
                    saved.get(),
                    "Changing the window size must not overwrite preferred column widths");
            var restored = fx(() -> new ExecutionLogConsole(context, session, Runnable::run));
            fx(() -> {
                restored.configureColumnWidths(remembered, ignored -> {});
                context.attach(restored);
                stage.setScene(new Scene(restored, 1200, 650));
                return null;
            });
            await(() ->
                    fx(() ->
                            restored.lookup("#execution-log-table") instanceof TableView<?> t
                                    && Math.abs(
                                                    t.getColumns().getFirst().getWidth()
                                                            - remembered.getFirst())
                                            < 1));
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            session.close();
        }
    }

    @Test
    void structuredConsoleShowsProjectPathsRelativelyWithoutChangingTheRecord() throws Exception {
        var session = new DefaultExecutionSession();
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                Messages.load(message -> fail(message)),
                                FontResources.load(message -> fail(message)),
                                settings -> {}));
        var console = fx(() -> new ExecutionLogConsole(context, session, Runnable::run));
        var path = temporary.resolve("src/main.pbs").toAbsolutePath().normalize().toString();
        fx(() -> {
            console.configureProjectRoot(temporary);
            return null;
        });
        var stage =
                fx(() -> {
                    var value = new Stage();
                    context.attach(console);
                    value.setScene(new Scene(console, 1000, 600));
                    value.show();
                    return value;
                });
        try {
            session.appendRuntimeLog(ExecutionLogSeverity.INFO, "Loading " + path);
            fx(() -> {
                console.refresh();
                var table = (TableView<?>) console.lookup("#execution-log-table");
                assertEquals("Loading ./src/main.pbs", table.getColumns().get(5).getCellData(0));
                return null;
            });
            assertEquals(
                    "Loading " + path,
                    session.queryLogs(ExecutionLogQuery.all()).entries().getFirst().message());
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            session.close();
        }
    }

    @Test
    void structuredConsoleFiltersSeveralLevelsAtOnce() throws Exception {
        var session = new DefaultExecutionSession();
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                Messages.load(message -> fail(message)),
                                FontResources.load(message -> fail(message)),
                                settings -> {}));
        var console = fx(() -> new ExecutionLogConsole(context, session, Runnable::run));
        var stage =
                fx(() -> {
                    var value = new Stage();
                    context.attach(console);
                    value.setScene(new Scene(console, 1000, 600));
                    value.show();
                    return value;
                });
        try {
            for (var level : ExecutionLogSeverity.values())
                session.appendRuntimeLog(level, level.name());
            fx(() -> {
                var menu = (MenuButton) console.lookup("#execution-log-level");
                assertTrue(menu.getPrefWidth() >= 160);
                for (var item : menu.getItems())
                    if (item instanceof CustomMenuItem row
                            && row.getContent() instanceof HBox box
                            && box.getChildren().getFirst() instanceof CheckBox choice
                            && Set.of("TRACE", "INFO", "ERROR").contains(choice.getText()))
                        item.fire();
                console.refresh();
                var table = (TableView<?>) console.lookup("#execution-log-table");
                assertEquals(2, table.getItems().size());
                assertEquals(
                        Set.of("DEBUG", "WARN"),
                        Set.of(
                                table.getColumns().get(1).getCellData(0),
                                table.getColumns().get(1).getCellData(1)));
                assertTrue(menu.getText().contains("DEBUG") && menu.getText().contains("WARN"));
                menu.getItems().getFirst().fire();
                console.refresh();
                assertEquals(5, table.getItems().size());
                return null;
            });
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            session.close();
        }
    }

    @Test
    void structuredConsoleFiltersByCheckedOrigins() throws Exception {
        var session = new DefaultExecutionSession();
        var lastQuery = new AtomicReference<ExecutionLogQuery>();
        var observedSession =
                (ExecutionSession)
                        Proxy.newProxyInstance(
                                ExecutionSession.class.getClassLoader(),
                                new Class<?>[] {ExecutionSession.class},
                                (proxy, method, args) -> {
                                    assertEquals("queryLogs", method.getName());
                                    var query = (ExecutionLogQuery) args[0];
                                    lastQuery.set(query);
                                    return session.queryLogs(query);
                                });
        var context =
                fx(() ->
                        new AppearanceContext(
                                PresentationSettings.defaults(Locale.ENGLISH),
                                Messages.load(message -> fail(message)),
                                FontResources.load(message -> fail(message)),
                                settings -> {}));
        var console = fx(() -> new ExecutionLogConsole(context, observedSession, Runnable::run));
        var stage =
                fx(() -> {
                    var value = new Stage();
                    context.attach(console);
                    value.setScene(new Scene(console, 1200, 650));
                    value.show();
                    return value;
                });
        try {
            consoleEvent(session, 1, false);
            consoleEvent(session, 2, false, "vm");
            session.appendRuntimeLog(ExecutionLogSeverity.INFO, "Local output");
            var menu = fx(() -> (MenuButton) console.lookup("#execution-log-origin"));
            fx(() -> {
                var items =
                        menu.getItems().stream()
                                .filter(item ->
                                        item instanceof CustomMenuItem
                                                && !(item instanceof SeparatorMenuItem))
                                .map(CustomMenuItem.class::cast)
                                .toList();
                assertEquals("All origins", menu.getText());
                assertTrue(items.stream().allMatch(item -> originCheck(item).isSelected()));
                assertOriginProjection(
                        console, session, lastQuery, "Frame 1", "Frame 2", "Local output");

                menu.show();
                assertTrue(menu.isShowing());
                var build = items.getFirst();
                assertEquals("BUILD", originCheck(build).getText());
                pressOriginKey(build, KeyCode.DOWN);
                pressOriginKey(build, KeyCode.DOWN);
                pressOriginKey(build, KeyCode.ENTER);
                assertFalse(
                        originCheck(build).isSelected(),
                        "Keyboard activation toggles the focused origin once");
                for (var item : items) {
                    if (!Set.of("BUILD", "app", "vm").contains(originCheck(item).getText()))
                        clickOrigin(item);
                }
                assertTrue(menu.isShowing(), "Changing a check keeps the origin popup open");
                assertEquals("2 origins", menu.getText());
                assertOriginProjection(console, session, lastQuery, "Frame 1", "Frame 2");
                captureOriginPopup(stage, menu.getItems().getFirst().getParentPopup());

                var vm =
                        items.stream()
                                .filter(item -> originCheck(item).getText().equals("vm"))
                                .findFirst()
                                .orElseThrow();
                var app =
                        items.stream()
                                .filter(item -> originCheck(item).getText().equals("app"))
                                .findFirst()
                                .orElseThrow();
                clickOrigin(vm);
                assertEquals("app", menu.getText());
                assertTrue(originCheck(app).isDisabled());
                clickOrigin(app);
                assertTrue(originCheck(app).isSelected());
                assertOriginProjection(console, session, lastQuery, "Frame 1");
                pressOriginKey(vm, KeyCode.ESCAPE);
                assertFalse(menu.isShowing());
                return null;
            });
            consoleEvent(session, 3, false, "vm");
            consoleEvent(session, 4, false);
            Thread.sleep(120);
            fx(() -> {
                assertOriginProjection(console, session, lastQuery, "Frame 1", "Frame 4");
                var search = (TextField) console.lookup("#execution-log-search");
                search.setText("4");
                assertOriginProjection(console, session, lastQuery, "Frame 4");
                search.clear();
                menu.show();
                menu.getItems().getFirst().fire();
                assertEquals("All origins", menu.getText());
                assertOriginProjection(
                        console,
                        session,
                        lastQuery,
                        "Frame 1",
                        "Frame 2",
                        "Local output",
                        "Frame 3",
                        "Frame 4");
                return null;
            });
        } finally {
            fx(() -> {
                stage.close();
                context.close();
                return null;
            });
            session.close();
        }
    }

    private static CheckBox originCheck(CustomMenuItem item) {
        return (CheckBox) ((HBox) item.getContent()).getChildren().getFirst();
    }

    private static void clickOrigin(CustomMenuItem item) {
        var row = item.getContent();
        row.fireEvent(
                new MouseEvent(
                        MouseEvent.MOUSE_CLICKED,
                        1,
                        1,
                        0,
                        0,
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
                        new PickResult(row, 1, 1)));
    }

    private static void pressOriginKey(CustomMenuItem item, KeyCode key) {
        item.getContent()
                .fireEvent(
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED, "", "", key, false, false, false, false));
    }

    private static void assertOriginProjection(
            ExecutionLogConsole console,
            ExecutionSession session,
            AtomicReference<ExecutionLogQuery> lastQuery,
            String... messages)
            throws Exception {
        console.refresh();
        assertEquals(
                List.of(messages),
                console.displayedEntries().stream().map(ExecutionLogEntry::message).toList());
        var displayedQuery = lastQuery.get();
        var exportQuery =
                new ExecutionLogQuery(
                        0,
                        2048,
                        displayedQuery.severities(),
                        displayedQuery.sources(),
                        displayedQuery.text(),
                        displayedQuery.properties(),
                        displayedQuery.name());
        var entries = new ObjectMapper().readTree(session.exportLogs(exportQuery)).path("entries");
        var exported = new ArrayList<String>();
        entries.forEach(entry -> exported.add(entry.path("message").textValue()));
        assertEquals(List.of(messages), exported);
    }

    private static void captureOriginPopup(Stage stage, ContextMenu popup) throws Exception {
        assertTrue(popup.isShowing());
        var scene = stage.getScene();
        var output = readImage(scene.snapshot(null));
        var menu = readImage(popup.getScene().snapshot(null));
        var graphics = output.createGraphics();
        try {
            int x = (int) Math.round(popup.getX() - stage.getX() - scene.getX());
            int y = (int) Math.round(popup.getY() - stage.getY() - scene.getY());
            graphics.drawImage(menu, x, y, null);
        } finally {
            graphics.dispose();
        }
        writeCapture(output, "structured-console-origin-subset.png");
    }

    private static void consoleEvent(
            DefaultExecutionSession session, long sequence, boolean failure) {
        consoleEvent(session, sequence, failure, "app");
    }

    private static void consoleEvent(
            DefaultExecutionSession session, long sequence, boolean failure, String source) {
        var properties =
                failure
                        ? Map.of(
                                "stage",
                                new LogValue("string", "commit"),
                                "code",
                                new LogValue("int32", -1))
                        : Map.of("frame", new LogValue("int32", (int) sequence));
        var message = failure ? "Bank load failed: commit\nsecond line" : "Frame " + sequence;
        var event =
                new StructuredLogEvent(
                        failure ? "beacon.room.bank_load_failed" : "beacon.frame",
                        "arena",
                        failure ? "Bank load failed: {stage}\nsecond line" : "Frame {frame}",
                        message,
                        "0",
                        properties,
                        new NativeLogContext(
                                "console-test",
                                source,
                                BigInteger.ZERO,
                                BigInteger.valueOf(sequence),
                                BigInteger.valueOf(sequence * 16),
                                BigInteger.valueOf(sequence),
                                source.equals("app")
                                        ? "12345678-1234-4234-8234-1234deadbeef"
                                        : null));
        session.appendRuntimeLog(
                new RuntimeLogEntry(
                        failure ? ExecutionLogSeverity.ERROR : ExecutionLogSeverity.INFO,
                        message,
                        Instant.now(),
                        event,
                        null));
    }

    static void pointer(ImageView image, EventType<MouseEvent> type, double x, double y) {
        var point = image.localToScene(x, y);
        image.fireEvent(
                new MouseEvent(
                        type,
                        point.getX(),
                        point.getY(),
                        0,
                        0,
                        MouseButton.PRIMARY,
                        1,
                        false,
                        false,
                        false,
                        false,
                        type != MouseEvent.MOUSE_RELEASED,
                        false,
                        false,
                        false,
                        false,
                        false,
                        new PickResult(image, point.getX(), point.getY())));
    }
}
