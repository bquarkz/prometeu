package p.studio.ui.javafx.arenas;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.geometry.Orientation;
import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.Separator;
import javafx.scene.control.Slider;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToolBar;
import javafx.scene.control.TreeView;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.assets.GlyphBanks.Bank;
import p.studio.api.assets.GlyphBanks.Entry;
import p.studio.api.assets.GlyphBanks.Palette;
import p.studio.api.assets.GlyphBanks.Tile;
import p.studio.api.project.DocumentHistory;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.Transform;
import p.studio.api.project.GameObjectDocument;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.project.ProjectPrefabLibrary;
import p.studio.api.project.SceneTilemap;
import p.studio.api.project.SceneTilemap.Cell;
import p.studio.api.session.ProjectSession;
import p.studio.core.project.ProjectPrefabFiles;
import p.studio.core.project.ProjectSceneFiles;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.appearance.FontResources;
import p.studio.ui.javafx.appearance.PresentationSettings;
import p.studio.ui.javafx.appearance.Theme;
import p.studio.ui.javafx.components.PixelIcons;
import p.studio.ui.javafx.i18n.Messages;

@Tag("integration")
class SceneViewDesktopTest {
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
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(15, TimeUnit.SECONDS);
    }

    @Test
    void releasedSpriteKeepsPreviewUntilSaveIsResolved() throws Exception {
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    var key = new SceneViewGeometry.Key("active", "sprite");
                    var pixels = new int[64];
                    Arrays.fill(pixels, 0xffff0000);
                    var sprite = new SceneViewGeometry.Sprite(key, 0, 0, 8, 8, pixels, 0, 0, 0);
                    canvas.setScene("active", Set.of("active"), 1, List.of(sprite));
                    canvas.setEditable(true);
                    canvas.setSelection(List.of(key));
                    canvas.deferVisualCommit(() -> {});
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 104, 104, true));
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_DRAGGED, 124, 104, true));
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 124, 104, false));
                    var image = canvas.snapshot(null, new WritableImage(200, 200));
                    assertTrue(image.getPixelReader().getColor(126, 106).getRed() > .8);
                    assertTrue(image.getPixelReader().getColor(106, 106).getRed() < .5);
                    canvas.finishVisualCommit();
                    canvas.setScene("active", Set.of("active"), 1, List.of(sprite));
                    var restored = canvas.snapshot(null, new WritableImage(200, 200));
                    assertTrue(restored.getPixelReader().getColor(106, 106).getRed() > .8);
                    return window;
                });
        fx(() -> {
            stage.close();
            return null;
        });
    }

    @Test
    void releasedTileKeepsPreviewUntilSaveIsResolved() throws Exception {
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    var map =
                            new SceneTilemap(
                                    UUID.randomUUID(),
                                    "Map",
                                    UUID.randomUUID(),
                                    8,
                                    0,
                                    0,
                                    0,
                                    1,
                                    1,
                                    List.of());
                    canvas.setScene(
                            "active", Set.of("active"), 1, List.of(), Set.of("active"), List.of());
                    canvas.setEditable(true);
                    canvas.editTilemap("active", map, true, ignored -> {}, null);
                    var image = new WritableImage(8, 8);
                    for (int y = 0; y < 8; y++)
                        for (int x = 0; x < 8; x++)
                            image.getPixelWriter().setArgb(x, y, 0xff00ff00);
                    canvas.tileBrush(
                            SceneViewCanvas.TileTool.BRUSH,
                            "tile",
                            "palette",
                            false,
                            false,
                            false,
                            image);
                    canvas.deferVisualCommit(() -> {});
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 117, 117, true));
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 117, 117, false));
                    var pending = canvas.snapshot(null, new WritableImage(200, 200));
                    assertTrue(pending.getPixelReader().getColor(120, 120).getGreen() > .5);
                    canvas.finishVisualCommit();
                    canvas.setScene(
                            "active", Set.of("active"), 1, List.of(), Set.of("active"), List.of());
                    var restored = canvas.snapshot(null, new WritableImage(200, 200));
                    assertTrue(restored.getPixelReader().getColor(120, 120).getGreen() < .5);
                    return window;
                });
        fx(() -> {
            stage.close();
            return null;
        });
    }

    @Test
    void cameraGuideAppearsOnlyWhenCameraIsSelected() throws Exception {
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    var camera = new SceneViewGeometry.Key("scene", "camera");
                    canvas.setScene("scene", Set.of("scene"), 1, List.of());
                    canvas.setWorldPositions(Map.of(camera, new long[] {-200, -100}));
                    canvas.setCameraObjects(Set.of(camera));
                    canvas.setViewport(new SceneViewCanvas.Viewport(0, 0, .25));
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 400, 300));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    return window;
                });
        try {
            int before =
                    fx(() ->
                            stage.getScene()
                                    .getRoot()
                                    .snapshot(null, new WritableImage(400, 300))
                                    .getPixelReader()
                                    .getArgb(200, 125));
            int after =
                    fx(() -> {
                        var canvas = (SceneViewCanvas) stage.getScene().getRoot();
                        canvas.setSelection(List.of(new SceneViewGeometry.Key("scene", "camera")));
                        return canvas.snapshot(null, new WritableImage(400, 300))
                                .getPixelReader()
                                .getArgb(200, 125);
                    });
            assertNotEquals(before, after);
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }

    @Test
    void rulerTicksDoNotDrawIntoCanvasEvenWithSelectedGizmo() throws Exception {
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    var key = new SceneViewGeometry.Key("active", "sprite");
                    canvas.setScene(
                            "active",
                            Set.of("active"),
                            1,
                            List.of(
                                    new SceneViewGeometry.Sprite(
                                            key, 0, 0, 1, 1, new int[] {0xffff0000}, 0, 0, 0)));
                    canvas.setSelection(List.of(key));
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    return window;
                });
        try {
            var image =
                    fx(() ->
                            stage.getScene().getRoot().snapshot(null, new WritableImage(200, 200)));
            assertEquals(0xff202327, image.getPixelReader().getArgb(100, 20));
            assertEquals(0xff202327, image.getPixelReader().getArgb(30, 100));
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }

    @Test
    void tilemapStrokeCommitsOnReleaseAndEscapeCancels() throws Exception {
        var result = new AtomicReference<SceneTilemap>();
        var count = new AtomicInteger();
        var map =
                new SceneTilemap(
                        UUID.randomUUID(), "Map", UUID.randomUUID(), 8, 0, 0, 0, 1, 1, List.of());
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    canvas.setEditable(true);
                    canvas.setScene(
                            "active", Set.of("active"), 1, List.of(), Set.of("active"), List.of());
                    canvas.editTilemap(
                            "active",
                            map,
                            true,
                            value -> {
                                result.set(value);
                                count.incrementAndGet();
                            },
                            null);
                    canvas.tileBrush(
                            SceneViewCanvas.TileTool.BRUSH,
                            "wall",
                            "palette",
                            true,
                            false,
                            false,
                            null);
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 117, 117, true));
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_DRAGGED, 141, 117, true));
                    assertEquals(0, count.get());
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 141, 117, false));
                    assertEquals(1, count.get());
                    assertEquals(
                            List.of(2, 3, 4, 5),
                            result.get().cells().stream().map(Cell::x).toList());
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 117, 133, true));
                    Event.fireEvent(
                            canvas,
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.ESCAPE,
                                    false,
                                    false,
                                    false,
                                    false));
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 117, 133, false));
                    assertEquals(1, count.get());
                    return window;
                });
        fx(() -> {
            stage.close();
            return null;
        });
    }

    @Test
    void largeTilemapRemainsVisibleAfterViewportMoves() throws Exception {
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    var image = new SceneViewGeometry.TilePixels(8, 8, new int[64]);
                    Arrays.fill(image.pixels(), 0xff22cc44);
                    var tiles = new ArrayList<SceneViewGeometry.MapTile>();
                    var id = UUID.randomUUID();
                    for (int y = 0; y < 256; y++)
                        for (int x = 0; x < 256; x++)
                            tiles.add(
                                    new SceneViewGeometry.MapTile(
                                            "active", id, x * 8L, y * 8L, 0, image));
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.setScene(
                            "active", Set.of("active"), 1, List.of(), Set.of("active"), tiles);
                    canvas.setViewport(new SceneViewCanvas.Viewport(1000, 1000, 1));
                    var first = canvas.snapshot(null, new WritableImage(200, 200));
                    assertTrue(first.getPixelReader().getColor(120, 120).getGreen() > .6);
                    canvas.setViewport(new SceneViewCanvas.Viewport(1800, 1800, 1));
                    var second = canvas.snapshot(null, new WritableImage(200, 200));
                    assertTrue(second.getPixelReader().getColor(120, 120).getGreen() > .6);
                    return window;
                });
        fx(() -> {
            stage.close();
            return null;
        });
    }

    @Test
    void tilemapFillOutsideBoundsShowsRejectionAndDoesNotEdit() throws Exception {
        var count = new AtomicInteger();
        var map =
                new SceneTilemap(
                        UUID.randomUUID(),
                        "Map",
                        UUID.randomUUID(),
                        8,
                        0,
                        0,
                        0,
                        1,
                        1,
                        List.of(new Cell(2, 2, "wall", "p", false, false)));
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    canvas.setEditable(true);
                    canvas.setScene(
                            "active", Set.of("active"), 1, List.of(), Set.of("active"), List.of());
                    canvas.editTilemap("active", map, true, value -> count.incrementAndGet(), null);
                    canvas.tileBrush(
                            SceneViewCanvas.TileTool.FILL, "floor", "p", false, false, false, null);
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_MOVED, 141, 141, false));
                    var image = canvas.snapshot(null, new WritableImage(200, 200));
                    var color = image.getPixelReader().getColor(144, 144);
                    assertTrue(color.getRed() > .8 && color.getGreen() < .3, color.toString());
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 141, 141, true));
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 141, 141, false));
                    assertEquals(0, count.get());
                    return window;
                });
        fx(() -> {
            stage.close();
            return null;
        });
    }

    @Test
    void tilemapFillShowsWaitCursorDuringPreviewAndRestoresIt() throws Exception {
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    canvas.setEditable(true);
                    canvas.setScene(
                            "active", Set.of("active"), 1, List.of(), Set.of("active"), List.of());
                    var map =
                            new SceneTilemap(
                                    UUID.randomUUID(),
                                    "Map",
                                    UUID.randomUUID(),
                                    8,
                                    0,
                                    0,
                                    0,
                                    1,
                                    1,
                                    List.of(new Cell(2, 2, "wall", "p", false, false)));
                    canvas.editTilemap("active", map, true, value -> {}, null);
                    canvas.tileBrush(
                            SceneViewCanvas.TileTool.FILL, "floor", "p", false, false, false, null);
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    canvas.setCursor(Cursor.CROSSHAIR);
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_MOVED, 117, 117, false));
                    assertEquals(Cursor.WAIT, canvas.getCursor());
                    return window;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline
                    && fx(() -> stage.getScene().getRoot().getCursor() == Cursor.WAIT))
                Thread.sleep(25);
            assertEquals(Cursor.CROSSHAIR, fx(() -> stage.getScene().getRoot().getCursor()));
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }

    @Test
    void tilemapFillIsCalculatedSynchronouslyAndCommitsOnRelease() throws Exception {
        var result = new AtomicReference<SceneTilemap>();
        var count = new AtomicInteger();
        var waitPulseObserved = new AtomicBoolean();
        var map =
                new SceneTilemap(
                        UUID.randomUUID(),
                        "Map",
                        UUID.randomUUID(),
                        8,
                        0,
                        0,
                        0,
                        1,
                        1,
                        List.of(
                                new Cell(2, 2, "wall", "p", false, false),
                                new Cell(3, 2, "wall", "p", false, false)));
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    canvas.tileErrors(error -> fail(error));
                    canvas.setEditable(true);
                    canvas.setScene(
                            "active", Set.of("active"), 1, List.of(), Set.of("active"), List.of());
                    canvas.editTilemap(
                            "active",
                            map,
                            true,
                            value -> {
                                result.set(value);
                                count.incrementAndGet();
                            },
                            null);
                    canvas.tileBrush(
                            SceneViewCanvas.TileTool.FILL, "floor", "p", false, false, false, null);
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 117, 117, true));
                    assertEquals(0, count.get());
                    assertEquals(Cursor.WAIT, window.getScene().getCursor());
                    assertFalse(canvas.pendingFill().toCompletableFuture().isDone());
                    Event.fireEvent(
                            canvas,
                            new KeyEvent(
                                    KeyEvent.KEY_PRESSED,
                                    "",
                                    "",
                                    KeyCode.ESCAPE,
                                    false,
                                    false,
                                    false,
                                    false));
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 117, 117, false));
                    assertEquals(0, count.get());
                    assertTrue(canvas.pendingFill().toCompletableFuture().isDone());
                    assertNull(window.getScene().getCursor());
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 117, 117, true));
                    new AnimationTimer() {
                        @Override
                        public void handle(long now) {
                            if (!canvas.pendingFill().toCompletableFuture().isDone()
                                    && window.getScene().getCursor() == Cursor.WAIT)
                                waitPulseObserved.set(true);
                            stop();
                        }
                    }.start();
                    Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 117, 117, false));
                    assertEquals(0, count.get());
                    assertFalse(canvas.pendingFill().toCompletableFuture().isDone());
                    return window;
                });
        try {
            fx(() -> ((SceneViewCanvas) stage.getScene().getRoot()).pendingFill())
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
            assertEquals(1, count.get());
            assertTrue(waitPulseObserved.get());
            assertNull(fx(() -> stage.getScene().getCursor()));
            assertEquals(
                    List.of("floor", "floor"),
                    result.get().cells().stream().map(Cell::tile).toList());
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }

    @Test
    void tilemapsAndSpritesFollowRuntimeLayerOrder() throws Exception {
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    var red =
                            new SceneViewGeometry.Sprite(
                                    new SceneViewGeometry.Key("active", "red"),
                                    0,
                                    0,
                                    2,
                                    1,
                                    new int[] {0xffff0000, 0xffff0000},
                                    0,
                                    0,
                                    0);
                    var green =
                            new SceneViewGeometry.Sprite(
                                    new SceneViewGeometry.Key("active", "green"),
                                    1,
                                    0,
                                    1,
                                    1,
                                    new int[] {0xff00ff00},
                                    1,
                                    0,
                                    1);
                    var image = new SceneViewGeometry.TilePixels(1, 1, new int[] {0xff0000ff});
                    var tiles =
                            List.of(
                                    new SceneViewGeometry.MapTile(
                                            "active", UUID.randomUUID(), 0, 0, 0, image),
                                    new SceneViewGeometry.MapTile(
                                            "active", UUID.randomUUID(), 1, 0, 0, image));
                    canvas.setScene(
                            "active",
                            Set.of("active"),
                            1,
                            List.of(red, green),
                            Set.of("active"),
                            tiles);
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    return window;
                });
        try {
            var image =
                    fx(() ->
                            stage.getScene().getRoot().snapshot(null, new WritableImage(200, 200)));
            assertEquals(0xff0000ff, image.getPixelReader().getArgb(100, 100));
            assertEquals(0xff00ff00, image.getPixelReader().getArgb(101, 100));
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }

    @Test
    void canvasDrawsOnlyVisibleScenesInLayerOrder() throws Exception {
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    canvas.setScene(
                            "active",
                            Set.of("active", "other"),
                            .5,
                            List.of(
                                    new SceneViewGeometry.Sprite(
                                            new SceneViewGeometry.Key("active", "red"),
                                            0,
                                            0,
                                            1,
                                            1,
                                            new int[] {0xffff0000},
                                            0,
                                            0,
                                            0),
                                    new SceneViewGeometry.Sprite(
                                            new SceneViewGeometry.Key("other", "blue"),
                                            0,
                                            0,
                                            1,
                                            1,
                                            new int[] {0xff0000ff},
                                            1,
                                            0,
                                            1)));
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    return window;
                });
        try {
            var image =
                    fx(() ->
                            stage.getScene().getRoot().snapshot(null, new WritableImage(200, 200)));
            int pixel = image.getPixelReader().getArgb(100, 100);
            assertTrue(((pixel >> 16) & 255) > 80);
            assertTrue((pixel & 255) > 80);
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }

    @Test
    void canvasMatchesRuntimeSourceOverForPartialAlpha() throws Exception {
        var stage =
                fx(() -> {
                    var canvas = new SceneViewCanvas();
                    canvas.setScene(
                            "active",
                            Set.of("active"),
                            1,
                            List.of(
                                    new SceneViewGeometry.Sprite(
                                            new SceneViewGeometry.Key("active", "background"),
                                            0,
                                            0,
                                            1,
                                            1,
                                            new int[] {0xff0000ff},
                                            0,
                                            0,
                                            0),
                                    new SceneViewGeometry.Sprite(
                                            new SceneViewGeometry.Key("active", "foreground"),
                                            0,
                                            0,
                                            1,
                                            1,
                                            new int[] {0x80ffffff},
                                            0,
                                            1,
                                            1)));
                    var window = new Stage();
                    window.setScene(new Scene(canvas, 200, 200));
                    window.show();
                    canvas.applyCss();
                    canvas.layout();
                    return window;
                });
        try {
            var image =
                    fx(() ->
                            stage.getScene().getRoot().snapshot(null, new WritableImage(200, 200)));
            assertEquals(0xff8080ff, image.getPixelReader().getArgb(100, 100));
        } finally {
            fx(() -> {
                stage.close();
                return null;
            });
        }
    }

    @Test
    void canvasSelectsVisiblePixelsAndEmitsOneIntegerMove() throws Exception {
        var selected = new AtomicReference<List<SceneViewGeometry.Key>>();
        var moved = new AtomicReference<SceneViewCanvas.Move>();
        var canvas =
                fx(() -> {
                    var view = new SceneViewCanvas();
                    view.setEditable(true);
                    int[] pixels = new int[100];
                    Arrays.fill(pixels, 0xffff0000);
                    view.setScene(
                            "active",
                            Set.of("active"),
                            .5,
                            List.of(
                                    new SceneViewGeometry.Sprite(
                                            new SceneViewGeometry.Key("active", "sprite"),
                                            0,
                                            0,
                                            10,
                                            10,
                                            pixels,
                                            0,
                                            0,
                                            0)));
                    view.onSelection(selected::set);
                    view.onMove(moved::set);
                    var window = new Stage();
                    window.setScene(new Scene(view, 200, 200));
                    window.show();
                    view.applyCss();
                    view.layout();
                    return view;
                });
        try {
            fx(() -> {
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 108, 108, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_DRAGGED, 111, 110, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 111, 110, false));
                return null;
            });
            assertEquals(List.of(new SceneViewGeometry.Key("active", "sprite")), selected.get());
            assertEquals(new SceneViewCanvas.Move(selected.get(), 3, 2), moved.get());
        } finally {
            fx(() -> {
                ((Stage) canvas.getScene().getWindow()).close();
                return null;
            });
        }
    }

    private static MouseEvent mouse(EventType<MouseEvent> type, double x, double y, boolean down) {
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
                down,
                false,
                false,
                false,
                false,
                false,
                null);
    }

    @Test
    void canvasRectangleSelectionAndEscapeCancel() throws Exception {
        var selected = new AtomicReference<List<SceneViewGeometry.Key>>();
        var moved = new AtomicReference<SceneViewCanvas.Move>();
        var canvas =
                fx(() -> {
                    var view = new SceneViewCanvas();
                    view.setEditable(true);
                    int[] pixels = new int[100];
                    Arrays.fill(pixels, 0xff00ff00);
                    view.setScene(
                            "active",
                            Set.of("active"),
                            .5,
                            List.of(
                                    new SceneViewGeometry.Sprite(
                                            new SceneViewGeometry.Key("active", "sprite"),
                                            0,
                                            0,
                                            10,
                                            10,
                                            pixels,
                                            0,
                                            0,
                                            0)));
                    view.onSelection(selected::set);
                    view.onMove(moved::set);
                    var window = new Stage();
                    window.setScene(new Scene(view, 200, 200));
                    window.show();
                    view.applyCss();
                    view.layout();
                    return view;
                });
        try {
            fx(() -> {
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 90, 90, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_DRAGGED, 105, 105, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 105, 105, false));
                assertEquals(
                        List.of(new SceneViewGeometry.Key("active", "sprite")), selected.get());
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 108, 108, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_DRAGGED, 120, 120, true));
                Event.fireEvent(
                        canvas,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ESCAPE,
                                false,
                                false,
                                false,
                                false));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 120, 120, false));
                return null;
            });
            assertNull(moved.get());
        } finally {
            fx(() -> {
                ((Stage) canvas.getScene().getWindow()).close();
                return null;
            });
        }
    }

    @Test
    void gizmoArrowConstrainsMovementToItsAxis() throws Exception {
        var moved = new AtomicReference<SceneViewCanvas.Move>();
        var canvas =
                fx(() -> {
                    var view = new SceneViewCanvas();
                    view.setEditable(true);
                    int[] pixels = new int[100];
                    Arrays.fill(pixels, 0xff00ff00);
                    var key = new SceneViewGeometry.Key("active", "sprite");
                    view.setScene(
                            "active",
                            Set.of("active"),
                            .5,
                            List.of(
                                    new SceneViewGeometry.Sprite(
                                            key, 0, 0, 10, 10, pixels, 0, 0, 0)));
                    view.setSelection(List.of(key));
                    view.onMove(moved::set);
                    var window = new Stage();
                    window.setScene(new Scene(view, 200, 200));
                    window.show();
                    view.applyCss();
                    view.layout();
                    return view;
                });
        try {
            fx(() -> {
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, 115, 100, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_DRAGGED, 122, 112, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, 122, 112, false));
                return null;
            });
            assertEquals(7, moved.get().dx());
            assertEquals(0, moved.get().dy());
        } finally {
            fx(() -> {
                ((Stage) canvas.getScene().getWindow()).close();
                return null;
            });
        }
    }

    @Test
    void authoringLogNavigatesToHiddenLockedSceneWithoutChangingItsState() throws Exception {
        ProjectSceneFiles.create(project, "A");
        var b = ProjectSceneFiles.create(project, "B");
        b.add(null, "object", "Problem");
        var path = project.resolve("scenes/B.json");
        var mapper = new ObjectMapper();
        var json = (ObjectNode) mapper.readTree(path.toFile());
        ((ObjectNode) json.withArray("gameObjects").get(0))
                .putArray("behaviours")
                .add("MissingBehaviour");
        Files.writeString(path, json.toString());
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "listScenes" -> ProjectSceneFiles.list(project);
                                            case "configuredScenePlay", "glyphBanks", "documents" ->
                                                    Optional.empty();
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var tab =
                            new ArenasTab(
                                    context,
                                    context::child,
                                    session,
                                    Runnable::run,
                                    failure::set,
                                    ignored -> {});
                    var pane = new TabPane(tab);
                    context.attach(pane);
                    var stage = new Stage();
                    stage.setScene(new Scene(pane, 1000, 700));
                    stage.show();
                    return stage;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var list =
                                (ListView<?>) window.getScene().lookup("#scene-authoring-problems");
                        return list != null
                                && !list.getItems().isEmpty()
                                && window.getScene().lookup("#scene-locked-B") != null;
                    })) Thread.sleep(25);
            fx(() -> {
                var toggle = (ToggleButton) window.getScene().lookup("#scene-authoring-toggle");
                var toolbar = (ToolBar) window.getScene().lookup("#scene-view-toolbar");
                var refresh = (Button) window.getScene().lookup("#scene-authoring-refresh");
                var undo = (Button) window.getScene().lookup("#scene-view-undo");
                var redo = (Button) window.getScene().lookup("#scene-view-redo");
                var label = (Label) window.getScene().lookup("#scene-view-opacity-label");
                assertTrue(toolbar.getItems().containsAll(List.of(toggle, refresh, undo, redo)));
                assertNull(window.getScene().lookup("#scene-view-objects"));
                assertTrue(toolbar.getItems().indexOf(refresh) < toolbar.getItems().indexOf(label));
                assertNotNull(toggle.getGraphic());
                assertNotNull(refresh.getGraphic());
                assertNotNull(undo.getGraphic());
                assertNotNull(redo.getGraphic());
                assertEquals("Authoring log", toggle.getAccessibleText());
                assertEquals("Undo", undo.getAccessibleText());
                assertEquals("Redo", redo.getAccessibleText());
                assertEquals(
                        "Opacity",
                        ((Label) window.getScene().lookup("#scene-view-opacity-label")).getText());
                window.getScene().getRoot().applyCss();
                window.getScene().getRoot().layout();
                var opacity = window.getScene().lookup("#scene-view-inactive-opacity");
                assertTrue(
                        opacity.localToScene(opacity.getBoundsInLocal()).getMinX()
                                > undo.localToScene(undo.getBoundsInLocal()).getMaxX());
                toggle.fire();
                assertFalse(state.get().sceneViewState().sceneLog().visible());
                toggle.fire();
                assertTrue(state.get().sceneViewState().sceneLog().visible());
                ((Button) window.getScene().lookup("#scene-visible-B")).fire();
                ((Button) window.getScene().lookup("#scene-locked-B")).fire();
                var list = (ListView<?>) window.getScene().lookup("#scene-authoring-problems");
                assertEquals(1, list.getItems().size());
                list.getSelectionModel().select(0);
                Event.fireEvent(
                        list,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                return null;
            });
            fx(() -> null);
            fx(() -> {
                var tree = (TreeView<?>) window.getScene().lookup("#arena-hierarchy");
                assertEquals("Problem", tree.getSelectionModel().getSelectedItem().getValue());
                var saved = state.get().sceneViewState();
                assertEquals("A", saved.activeScene());
                var entry =
                        saved.scenes().stream()
                                .filter(item -> item.name().equals("B"))
                                .findFirst()
                                .orElseThrow();
                assertFalse(entry.visible());
                assertTrue(entry.locked());
                return null;
            });
            ((ObjectNode) json.withArray("gameObjects").get(0)).remove("behaviours");
            Files.writeString(path, json.toString());
            fx(() -> {
                ((Button) window.getScene().lookup("#scene-authoring-refresh")).fire();
                return null;
            });
            fx(() -> null);
            fx(() -> {
                assertTrue(
                        ((ListView<?>) window.getScene().lookup("#scene-authoring-problems"))
                                .getItems()
                                .isEmpty());
                return null;
            });
            assertNull(failure.get(), () -> String.valueOf(failure.get()));
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void hierarchyControlsChangeOnlyLocalSceneViewState() throws Exception {
        ProjectSceneFiles.create(project, "A");
        ProjectSceneFiles.create(project, "B");
        var sceneA = Files.readAllBytes(project.resolve("scenes/A.json"));
        var sceneB = Files.readAllBytes(project.resolve("scenes/B.json"));
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var appearance = new AtomicReference<AppearanceContext>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "listScenes" -> ProjectSceneFiles.list(project);
                                            case "configuredScenePlay", "glyphBanks", "documents" ->
                                                    Optional.empty();
                                            case "toString" -> "test project";
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var tab =
                            new ArenasTab(
                                    context,
                                    context::child,
                                    session,
                                    Runnable::run,
                                    failure::set,
                                    ignored -> {});
                    var pane = new TabPane(tab);
                    context.attach(pane);
                    appearance.set(context);
                    var result = new Stage();
                    result.setScene(new Scene(pane, 1000, 700));
                    result.show();
                    return result;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && fx(() -> {
                        var first = (Button) window.getScene().lookup("#scene-active-A");
                        return window.getScene().lookup("#scene-active-B") == null
                                || first == null
                                || !first.getGraphic()
                                        .getStyleClass()
                                        .contains("arena-scene-active");
                    })) Thread.sleep(25);
            fx(() -> {
                var button = (Button) window.getScene().lookup("#scene-active-B");
                assertNotNull(button);
                var empty = window.getScene().lookup(".scene-view-empty");
                assertNotNull(empty);
                assertTrue(empty.localToScene(empty.getBoundsInLocal()).getMinY() > 350);
                for (var theme : List.of(Theme.DARK, Theme.LIGHT)) {
                    appearance.get().update(appearance.get().settings().withTheme(theme));
                    window.getScene().getRoot().applyCss();
                    var first = (Button) window.getScene().lookup("#scene-active-A");
                    var activeIcon = (Region) first.getGraphic();
                    var inactiveIcon = (Region) button.getGraphic();
                    assertEquals(
                            Color.web(theme == Theme.DARK ? "#edce62" : "#926500"),
                            activeIcon.getBackground().getFills().getFirst().getFill());
                    assertEquals(
                            Color.web(theme == Theme.DARK ? "#a9c8ff" : "#4942a6"),
                            inactiveIcon.getBackground().getFills().getFirst().getFill());
                    var visibility = (Button) window.getScene().lookup("#scene-visible-B");
                    var holder = (StackPane) visibility.getGraphic();
                    var eye = (SVGPath) holder.getChildren().getFirst();
                    assertEquals(
                            Color.web(theme == Theme.DARK ? "#f5efdf" : "#302a3b"), eye.getFill());
                }
                var lock = (Button) window.getScene().lookup("#scene-locked-B");
                assertNotNull(lock);
                assertEquals("", lock.getText());
                var eye = (Button) window.getScene().lookup("#scene-visible-B");
                assertNotNull(eye);
                assertEquals(
                        lock.localToScene(lock.getBoundsInLocal()).getMaxX(),
                        eye.localToScene(eye.getBoundsInLocal()).getMinX(),
                        1.0);
                var icon = (StackPane) lock.getGraphic();
                var glyph = (SVGPath) icon.getChildren().getFirst();
                assertEquals(
                        PixelIcons.path("UNLOCK", appearance.get().settings().iconSet()),
                        glyph.getContent());
                lock.fire();
                return null;
            });
            fx(() -> {
                var lock = (Button) window.getScene().lookup("#scene-locked-B");
                var icon = (StackPane) lock.getGraphic();
                var glyph = (SVGPath) icon.getChildren().getFirst();
                assertEquals(
                        PixelIcons.path("LOCK", appearance.get().settings().iconSet()),
                        glyph.getContent());
                ((Button) window.getScene().lookup("#scene-active-B")).fire();
                return null;
            });
            assertEquals("B", state.get().sceneViewState().activeScene());
            assertFalse(
                    state.get().sceneViewState().scenes().stream()
                            .filter(entry -> entry.name().equals("B"))
                            .findFirst()
                            .orElseThrow()
                            .locked());
            fx(() -> {
                var opacity = (Slider) window.getScene().lookup("#scene-view-inactive-opacity");
                assertNotNull(opacity);
                opacity.setValue(.25);
                return null;
            });
            assertEquals(.25, state.get().sceneViewState().inactiveOpacity());
            assertArrayEquals(sceneA, Files.readAllBytes(project.resolve("scenes/A.json")));
            assertArrayEquals(sceneB, Files.readAllBytes(project.resolve("scenes/B.json")));
            assertNull(failure.get());
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void objectVisibilityIsInheritedAndLocalPreferencesSurvive() throws Exception {
        var document = ProjectSceneFiles.create(project, "A");
        document.add(null, "parent", "Parent");
        document.add("parent", "child", "Child");
        var before = Files.readAllBytes(project.resolve("scenes/A.json"));
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "listScenes" -> ProjectSceneFiles.list(project);
                                            case "configuredScenePlay", "glyphBanks", "documents" ->
                                                    Optional.empty();
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var tab =
                            new ArenasTab(
                                    context,
                                    context::child,
                                    session,
                                    Runnable::run,
                                    failure::set,
                                    ignored -> {});
                    var result = new Stage();
                    result.setScene(new Scene(new TabPane(tab), 1000, 700));
                    result.show();
                    return result;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && fx(() -> window.getScene().lookup("#scene-active-A") == null))
                Thread.sleep(25);
            fx(() -> {
                var tree = (ArenaHierarchy) window.getScene().lookup("#arena-hierarchy");
                tree.selectFromSceneView(List.of(new SceneViewGeometry.Key("A", "child")));
                tree.applyCss();
                tree.layout();
                return null;
            });
            fx(() -> {
                var sceneEye = (Button) window.getScene().lookup("#scene-visible-A");
                var parentEye = (Button) window.getScene().lookup("#object-visible-A-parent");
                var childEye = (Button) window.getScene().lookup("#object-visible-A-child");
                assertNotNull(sceneEye);
                assertNotNull(parentEye);
                assertNotNull(childEye);
                var icon = (StackPane) childEye.getGraphic();
                var glyph = (SVGPath) icon.getChildren().getFirst();
                var buttonBounds = childEye.localToScene(childEye.getBoundsInLocal());
                var glyphBounds = glyph.localToScene(glyph.getBoundsInLocal());
                assertTrue(glyphBounds.getWidth() >= 16);
                assertEquals(
                        (buttonBounds.getMinX() + buttonBounds.getMaxX()) / 2,
                        (glyphBounds.getMinX() + glyphBounds.getMaxX()) / 2,
                        1.0);
                assertEquals(
                        (buttonBounds.getMinY() + buttonBounds.getMaxY()) / 2,
                        (glyphBounds.getMinY() + glyphBounds.getMaxY()) / 2,
                        1.0);
                assertEquals(
                        sceneEye.localToScene(sceneEye.getBoundsInLocal()).getMinX(),
                        parentEye.localToScene(parentEye.getBoundsInLocal()).getMinX(),
                        1.0);
                assertEquals(
                        sceneEye.localToScene(sceneEye.getBoundsInLocal()).getMinX(),
                        childEye.localToScene(childEye.getBoundsInLocal()).getMinX(),
                        1.0);
                childEye.fire();
                return null;
            });
            fx(() -> {
                var panel = (SceneViewPanel) window.getScene().lookup("#scene-view");
                var parent = new SceneViewGeometry.Key("A", "parent");
                var child = new SceneViewGeometry.Key("A", "child");
                assertFalse(panel.isObjectEffectivelyVisible(child));
                panel.toggleObjectVisible("A", "parent");
                assertFalse(panel.isObjectEffectivelyVisible(parent));
                assertFalse(panel.isObjectEffectivelyVisible(child));
                panel.toggleObjectVisible("A", "parent");
                assertTrue(panel.isObjectEffectivelyVisible(parent));
                assertFalse(panel.isObjectEffectivelyVisible(child));
                assertFalse(panel.isObjectVisible("A", "child"));
                panel.toggleObjectVisible("A", "child");
                assertTrue(panel.isObjectEffectivelyVisible(child));
                return null;
            });
            assertEquals(
                    List.of(), state.get().sceneViewState().scenes().getFirst().hiddenObjects());
            assertArrayEquals(before, Files.readAllBytes(project.resolve("scenes/A.json")));
            assertNull(failure.get());
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void malformedPrefabAppearsInAuthoringLogAndCanBeRefreshedAfterRepair() throws Exception {
        var library = new ProjectPrefabFiles(project);
        var asset = library.create("Rig");
        var path = project.resolve("prefabs").resolve(asset.id() + ".json");
        var valid = Files.readString(path);
        Files.writeString(path, "{invalid");
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "prefabs" -> library;
                                            case "glyphBanks" -> Optional.empty();
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var pane =
                            new TabPane(
                                    new PrefabsTab(
                                            context,
                                            context::child,
                                            session,
                                            Runnable::run,
                                            failure::set));
                    context.attach(pane);
                    var stage = new Stage();
                    stage.setScene(new Scene(pane, 1000, 700));
                    stage.show();
                    return stage;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var list =
                                (ListView<?>)
                                        window.getScene().lookup("#prefab-authoring-problems");
                        return list != null && !list.getItems().isEmpty();
                    })) Thread.sleep(25);
            fx(() -> {
                var list =
                        (ListView<AuthoringIssue>)
                                window.getScene().lookup("#prefab-authoring-problems");
                assertEquals("documentInvalid", list.getItems().getFirst().code());
                return null;
            });
            assertNull(failure.get());
            Files.writeString(path, valid);
            fx(() -> {
                ((Button) window.getScene().lookup("#prefab-authoring-refresh")).fire();
                return null;
            });
            fx(() -> null);
            fx(() -> {
                assertTrue(
                        ((ListView<?>) window.getScene().lookup("#prefab-authoring-problems"))
                                .getItems()
                                .isEmpty());
                assertNotNull(
                        ((TreeView<?>) window.getScene().lookup("#prefab-source-tree")).getRoot());
                return null;
            });
            assertNull(failure.get());
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void prefabAuthoringLogRevalidatesAndDoesNotReportExpectedProblemsAsFailures()
            throws Exception {
        var scene = ProjectSceneFiles.create(project, "Arena");
        scene.add(null, "root", "Root");
        scene.add("root", "child", "Child");
        var asset = scene.createPrefab("root", "Rig").getFirst().prefab().asset();
        var path = project.resolve("prefabs").resolve(asset.id() + ".json");
        var mapper = new ObjectMapper();
        var json = (ObjectNode) mapper.readTree(path.toFile());
        var root = (ObjectNode) json.withArray("gameObjects").get(0);
        ((ObjectNode) root.withArray("children").get(0))
                .putArray("behaviours")
                .add("MissingBehaviour");
        Files.writeString(path, json.toString());
        var library = new ProjectPrefabFiles(project);
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "prefabs" -> library;
                                            case "glyphBanks" -> Optional.empty();
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var pane =
                            new TabPane(
                                    new PrefabsTab(
                                            context,
                                            context::child,
                                            session,
                                            Runnable::run,
                                            failure::set));
                    context.attach(pane);
                    var stage = new Stage();
                    stage.setScene(new Scene(pane, 1000, 700));
                    stage.show();
                    return stage;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var list =
                                (ListView<?>)
                                        window.getScene().lookup("#prefab-authoring-problems");
                        return list != null && !list.getItems().isEmpty();
                    })) Thread.sleep(25);
            fx(() -> {
                var list = (ListView<?>) window.getScene().lookup("#prefab-authoring-problems");
                assertEquals(1, list.getItems().size());
                var dock = (AuthoringLog) window.getScene().lookup("#prefab-authoring-dock");
                assertNull(dock.getTop());
                var toolbar = (ToolBar) window.getScene().lookup("#prefab-view-toolbar");
                assertEquals(
                        List.of(
                                "#prefab-view-undo",
                                "#prefab-view-redo",
                                "#prefab-authoring-toggle",
                                "#prefab-authoring-refresh"),
                        toolbar.getItems().stream().map(node -> "#" + node.getId()).toList());
                assertNotNull(
                        ((ToggleButton) window.getScene().lookup("#prefab-authoring-toggle"))
                                .getGraphic());
                assertNotNull(
                        ((Button) window.getScene().lookup("#prefab-authoring-refresh"))
                                .getGraphic());
                assertNotNull(
                        ((Button) window.getScene().lookup("#prefab-view-undo")).getGraphic());
                assertNotNull(
                        ((Button) window.getScene().lookup("#prefab-view-redo")).getGraphic());
                var name = (TextField) window.getScene().lookup("#inspected-name");
                name.setText("Draft");
                list.getSelectionModel().select(0);
                Event.fireEvent(
                        list,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                var tree = (TreeView<?>) window.getScene().lookup("#prefab-source-tree");
                assertEquals(
                        "root",
                        ((EditorScene.GameObject)
                                        tree.getSelectionModel().getSelectedItem().getValue())
                                .id());
                assertEquals("Draft", name.getText());
                name.setText("Rig");
                Event.fireEvent(
                        list,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.ENTER,
                                false,
                                false,
                                false,
                                false));
                assertEquals(
                        "child",
                        ((EditorScene.GameObject)
                                        tree.getSelectionModel().getSelectedItem().getValue())
                                .id());
                return null;
            });
            ((ObjectNode) root.withArray("children").get(0)).remove("behaviours");
            Files.writeString(path, json.toString());
            fx(() -> {
                ((Button) window.getScene().lookup("#prefab-authoring-refresh")).fire();
                return null;
            });
            fx(() -> null);
            fx(() -> {
                assertTrue(
                        ((ListView<?>) window.getScene().lookup("#prefab-authoring-problems"))
                                .getItems()
                                .isEmpty());
                return null;
            });
            assertNull(failure.get(), () -> String.valueOf(failure.get()));
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void prefabSchemaRefreshDefersWhileInspectorHasDraft() throws Exception {
        var schemas = Files.createDirectories(project.resolve("behaviours"));
        var schema = schemas.resolve("Motor.json");
        Files.writeString(
                schema, "{\"fields\":[{\"id\":\"power\",\"type\":\"int\",\"default\":3}]}");
        var scene = ProjectSceneFiles.create(project, "Arena");
        scene.add(null, "root", "Root");
        var asset = scene.createPrefab("root", "Rig").getFirst().prefab().asset();
        var path = project.resolve("prefabs").resolve(asset.id() + ".json");
        var mapper = new ObjectMapper();
        var data = (ObjectNode) mapper.readTree(path.toFile());
        var root = (ObjectNode) data.withArray("gameObjects").get(0);
        root.putArray("behaviours").add("Motor");
        root.putObject("behaviourProperties").putObject("Motor").put("power", 5);
        mapper.writeValue(path.toFile(), data);
        var saved = Files.readString(path);
        var library = new ProjectPrefabFiles(project);
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "prefabs" -> library;
                                            case "glyphBanks" -> Optional.empty();
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var tab = new AtomicReference<PrefabsTab>();
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    tab.set(
                            new PrefabsTab(
                                    context, context::child, session, Runnable::run, failure::set));
                    var pane = new TabPane(tab.get());
                    context.attach(pane);
                    var stage = new Stage();
                    stage.setScene(new Scene(pane, 1000, 700));
                    stage.show();
                    return stage;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> window.getScene().lookup("#behaviour-Motor-power") != null))
                Thread.sleep(25);
            fx(() -> {
                assertNotNull(window.getScene().lookup("#behaviour-Motor-power"));
                ((TextField) window.getScene().lookup("#inspected-name")).setText("Draft");
                return null;
            });
            Files.writeString(schema, "{\"fields\":[]}");
            fx(() -> {
                tab.get().refreshBehaviours();
                return null;
            });
            fx(() -> {
                assertEquals(
                        "Draft",
                        ((TextField) window.getScene().lookup("#inspected-name")).getText());
                assertNotNull(window.getScene().lookup("#behaviour-Motor-power"));
                ((TextField) window.getScene().lookup("#inspected-name")).setText("Rig");
                return null;
            });
            fx(() -> null);
            fx(() -> null);
            fx(() -> {
                assertNull(window.getScene().lookup("#behaviour-Motor-power"));
                return null;
            });
            assertEquals(saved, Files.readString(path));
            assertNull(failure.get(), () -> String.valueOf(failure.get()));
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void prefabHierarchyAddsChildAndSharesUndoHistory() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Arena");
        scene.add(null, "root", "Root");
        var asset = scene.createPrefab("root", "Rig").getFirst().prefab().asset();
        var library = new ProjectPrefabFiles(project);
        var source = library.open(asset);
        var sceneBytes = Files.readAllBytes(project.resolve("scenes/Arena.json"));
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "prefabs" -> library;
                                            case "glyphBanks" -> Optional.empty();
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var pane =
                            new TabPane(
                                    new PrefabsTab(
                                            context,
                                            context::child,
                                            session,
                                            Runnable::run,
                                            failure::set));
                    context.attach(pane);
                    var stage = new Stage();
                    stage.setScene(new Scene(pane, 1000, 700));
                    stage.show();
                    return stage;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var tree = (TreeView<?>) window.getScene().lookup("#prefab-source-tree");
                        return tree != null && tree.getRoot() != null;
                    })) Thread.sleep(25);
            fx(() -> {
                var tree = (TreeView<?>) window.getScene().lookup("#prefab-source-tree");
                tree.getSelectionModel().clearAndSelect(0);
                var menu = (MenuButton) window.getScene().lookup("#prefab-commands");
                menu.show();
                var action =
                        menu.getItems().stream()
                                .filter(item -> "arena-newObject".equals(item.getId()))
                                .findFirst()
                                .orElseThrow();
                assertFalse(action.isDisable());
                action.fire();
                return null;
            });
            fx(() -> {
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
                ((TextField) pane.lookup("#arena-new-name")).setText("Sensor");
                ((Button) pane.lookupButton(ButtonType.OK)).fire();
                return null;
            });
            fx(() -> null);
            assertNull(failure.get(), () -> String.valueOf(failure.get()));
            assertEquals("Sensor", source.load().getFirst().children().getFirst().name());
            assertEquals("Sensor", scene.load().getFirst().children().getFirst().name());
            assertArrayEquals(sceneBytes, Files.readAllBytes(project.resolve("scenes/Arena.json")));
            fx(() -> {
                ((Button) window.getScene().lookup("#prefab-view-undo")).fire();
                return null;
            });
            fx(() -> null);
            assertTrue(source.load().getFirst().children().isEmpty());
            fx(() -> {
                ((Button) window.getScene().lookup("#prefab-view-redo")).fire();
                return null;
            });
            fx(() -> null);
            assertEquals("Sensor", source.load().getFirst().children().getFirst().name());
            assertThrows(IllegalArgumentException.class, () -> source.remove("root"));
            fx(() -> {
                var tree = (TreeView<?>) window.getScene().lookup("#prefab-source-tree");
                tree.getSelectionModel().clearAndSelect(0);
                var menu = (MenuButton) window.getScene().lookup("#prefab-commands");
                menu.show();
                assertTrue(
                        menu.getItems().stream()
                                .filter(item -> "arena-delete".equals(item.getId()))
                                .findFirst()
                                .orElseThrow()
                                .isDisable());
                menu.hide();
                tree.getSelectionModel().clearAndSelect(1);
                Event.fireEvent(
                        tree,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.DELETE,
                                false,
                                false,
                                false,
                                false));
                return null;
            });
            fx(() -> {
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
                ((Button) pane.lookupButton(ButtonType.CANCEL)).fire();
                return null;
            });
            assertEquals("Sensor", source.load().getFirst().children().getFirst().name());
            fx(() -> {
                var tree = (TreeView<?>) window.getScene().lookup("#prefab-source-tree");
                Event.fireEvent(
                        tree,
                        new KeyEvent(
                                KeyEvent.KEY_PRESSED,
                                "",
                                "",
                                KeyCode.DELETE,
                                false,
                                false,
                                false,
                                false));
                return null;
            });
            fx(() -> {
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
                ((Button) pane.lookupButton(ButtonType.OK)).fire();
                return null;
            });
            fx(() -> null);
            assertTrue(source.load().getFirst().children().isEmpty());
            assertTrue(scene.load().getFirst().children().isEmpty());
            assertArrayEquals(sceneBytes, Files.readAllBytes(project.resolve("scenes/Arena.json")));
            fx(() -> {
                ((Button) window.getScene().lookup("#prefab-view-undo")).fire();
                return null;
            });
            fx(() -> null);
            assertEquals("Sensor", source.load().getFirst().children().getFirst().name());
            fx(() -> {
                ((Button) window.getScene().lookup("#prefab-view-redo")).fire();
                return null;
            });
            fx(() -> null);
            assertTrue(source.load().getFirst().children().isEmpty());
            assertNull(failure.get(), () -> String.valueOf(failure.get()));
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void prefabCanvasMovesSourceAndSharesInspectorHistory() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Arena");
        scene.add(null, "root", "Root");
        scene.add("root", "child", "Child");
        var instance = scene.createPrefab("root", "Rig").getFirst();
        var library = new ProjectPrefabFiles(project);
        var source = library.open(instance.prefab().asset());
        var otherAsset = library.create("ZZZ");
        var initialScene = Files.readAllBytes(project.resolve("scenes/Arena.json"));
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var changes = new AtomicInteger();
        var savedZoom = new AtomicReference<Double>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "prefabs" -> library;
                                            case "glyphBanks" -> Optional.empty();
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var tab =
                            new PrefabsTab(
                                    context, context::child, session, Runnable::run, failure::set);
                    tab.onSourceChanged(changes::incrementAndGet);
                    var pane = new TabPane(tab);
                    context.attach(pane);
                    var stage = new Stage();
                    stage.setScene(new Scene(pane, 1000, 700));
                    stage.show();
                    return stage;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var tree = (TreeView<?>) window.getScene().lookup("#prefab-source-tree");
                        return tree != null && tree.getRoot() != null;
                    })) Thread.sleep(25);
            fx(() -> {
                @SuppressWarnings("unchecked")
                var tree =
                        (TreeView<EditorScene.GameObject>)
                                window.getScene().lookup("#prefab-source-tree");
                assertNotNull(tree.getRoot());
                tree.getSelectionModel().clearSelection();
                tree.getSelectionModel().select(tree.getRoot());
                tree.getSelectionModel().select(tree.getRoot().getChildren().getFirst());
                var view = (PrefabView) window.getScene().lookup("#prefab-view");
                var canvas = (SceneViewCanvas) view.getCenter();
                canvas.setViewport(new SceneViewCanvas.Viewport(0, 0, 1));
                var point = canvas.localToScene(canvas.getWidth() / 2, canvas.getHeight() / 2);
                double x = point.getX(), y = point.getY();
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, x, y, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_DRAGGED, x + 7, y + 9, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, x + 7, y + 9, false));
                return null;
            });
            fx(() -> null);
            assertNull(failure.get(), () -> String.valueOf(failure.get()));
            assertEquals(new Transform(7, 9), source.load().getFirst().transform());
            assertEquals(
                    Transform.IDENTITY, source.load().getFirst().children().getFirst().transform());
            assertArrayEquals(
                    initialScene, Files.readAllBytes(project.resolve("scenes/Arena.json")));
            assertEquals(Transform.IDENTITY, scene.load().getFirst().transform());
            fx(() -> {
                @SuppressWarnings("unchecked")
                var tree =
                        (TreeView<EditorScene.GameObject>)
                                window.getScene().lookup("#prefab-source-tree");
                tree.getSelectionModel().clearSelection();
                tree.getSelectionModel().select(tree.getRoot());
                var name = (TextField) window.getScene().lookup("#inspected-name");
                name.setText("Renamed");
                ((Button) window.getScene().lookup("#inspector-apply")).fire();
                return null;
            });
            fx(() -> null);
            assertEquals("Renamed", source.load().getFirst().name());
            fx(() -> {
                var canvas =
                        (SceneViewCanvas)
                                ((PrefabView) window.getScene().lookup("#prefab-view")).getCenter();
                var point = canvas.localToScene(canvas.getWidth() / 2, canvas.getHeight() / 2);
                Event.fireEvent(
                        canvas,
                        new ScrollEvent(
                                ScrollEvent.SCROLL,
                                point.getX(),
                                point.getY(),
                                point.getX(),
                                point.getY(),
                                false,
                                false,
                                false,
                                false,
                                false,
                                false,
                                0,
                                400,
                                0,
                                400,
                                ScrollEvent.HorizontalTextScrollUnits.NONE,
                                0,
                                ScrollEvent.VerticalTextScrollUnits.NONE,
                                0,
                                0,
                                null));
                return null;
            });
            var savedView =
                    state.get().sceneViewState().prefabViews().stream()
                            .filter(entry ->
                                    entry.id().equals(instance.prefab().asset().id().toString()))
                            .findFirst()
                            .orElseThrow();
            savedZoom.set(savedView.zoom());
            assertNotEquals(1, savedZoom.get());
            assertEquals(1, state.get().sceneViewState().zoom());
            fx(() -> {
                @SuppressWarnings("unchecked")
                var list = (ListView<EditorScene.Prefab>) window.getScene().lookup("#prefab-list");
                list.getSelectionModel().select(otherAsset);
                return null;
            });
            fx(() -> null);
            fx(() -> {
                @SuppressWarnings("unchecked")
                var tree =
                        (TreeView<EditorScene.GameObject>)
                                window.getScene().lookup("#prefab-source-tree");
                assertEquals("ZZZ", tree.getRoot().getValue().name());
                @SuppressWarnings("unchecked")
                var list = (ListView<EditorScene.Prefab>) window.getScene().lookup("#prefab-list");
                list.getSelectionModel().select(instance.prefab().asset());
                return null;
            });
            fx(() -> null);
            assertEquals("Renamed", source.load().getFirst().name());
            fx(() -> {
                var canvas =
                        (SceneViewCanvas)
                                ((PrefabView) window.getScene().lookup("#prefab-view")).getCenter();
                var zoom = SceneViewCanvas.class.getDeclaredField("zoom");
                zoom.setAccessible(true);
                assertEquals(savedZoom.get(), zoom.getDouble(canvas), .00001);
                return null;
            });
            fx(() -> {
                ((Button) window.getScene().lookup("#prefab-view-undo")).fire();
                return null;
            });
            fx(() -> null);
            assertEquals("Rig", source.load().getFirst().name());
            assertEquals(new Transform(7, 9), source.load().getFirst().transform());
            fx(() -> {
                ((Button) window.getScene().lookup("#prefab-view-undo")).fire();
                return null;
            });
            fx(() -> null);
            assertEquals(Transform.IDENTITY, source.load().getFirst().transform());
            fx(() -> {
                ((Button) window.getScene().lookup("#prefab-view-redo")).fire();
                return null;
            });
            fx(() -> null);
            assertEquals(new Transform(7, 9), source.load().getFirst().transform());
            assertTrue(changes.get() >= 3);
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && fx(() -> window.getScene().lookup("#prefab-object-visible-child") == null))
                Thread.sleep(25);
            fx(() -> {
                var eye = (Button) window.getScene().lookup("#prefab-object-visible-child");
                assertNotNull(eye);
                eye.fire();
                return null;
            });
            fx(() -> {
                var eye = (Button) window.getScene().lookup("#prefab-object-visible-root");
                assertNotNull(eye);
                eye.fire();
                return null;
            });
            fx(() -> {
                var view = (PrefabView) window.getScene().lookup("#prefab-view");
                var parent =
                        new SceneViewGeometry.Key(
                                instance.prefab().asset().id().toString(), "root");
                var child =
                        new SceneViewGeometry.Key(
                                instance.prefab().asset().id().toString(), "child");
                assertFalse(view.effectivelyVisible(parent));
                assertFalse(view.effectivelyVisible(child));
                ((Button) window.getScene().lookup("#prefab-object-visible-root")).fire();
                return null;
            });
            fx(() -> {
                var view = (PrefabView) window.getScene().lookup("#prefab-view");
                var parent =
                        new SceneViewGeometry.Key(
                                instance.prefab().asset().id().toString(), "root");
                var child =
                        new SceneViewGeometry.Key(
                                instance.prefab().asset().id().toString(), "child");
                assertTrue(view.effectivelyVisible(parent));
                assertFalse(view.effectivelyVisible(child));
                ((Button) window.getScene().lookup("#prefab-object-visible-child")).fire();
                return null;
            });
            fx(() -> {
                var view = (PrefabView) window.getScene().lookup("#prefab-view");
                assertTrue(
                        view.effectivelyVisible(
                                new SceneViewGeometry.Key(
                                        instance.prefab().asset().id().toString(), "child")));
                return null;
            });
            assertArrayEquals(
                    initialScene, Files.readAllBytes(project.resolve("scenes/Arena.json")));
            fx(() -> {
                var tabs = (TabPane) window.getScene().getRoot();
                tabs.getTabs().add(new Tab("Other"));
                tabs.getSelectionModel().select(1);
                return null;
            });
            var beforeExternal = source.load().getFirst();
            source.edit(
                    beforeExternal,
                    beforeExternal.name(),
                    new Transform(17, 19),
                    Map.of(),
                    Set.of());
            fx(() -> {
                ((TabPane) window.getScene().getRoot()).getSelectionModel().select(0);
                return null;
            });
            fx(() -> null);
            fx(() -> {
                @SuppressWarnings("unchecked")
                var tree =
                        (TreeView<EditorScene.GameObject>)
                                window.getScene().lookup("#prefab-source-tree");
                assertEquals(new Transform(17, 19), tree.getRoot().getValue().transform());
                return null;
            });
            assertNull(failure.get());
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void updatingPrefabDoesNotDiscardSceneInspectorDraft() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Arena");
        scene.add(null, "root", "Root");
        scene.createPrefab("root", "Rig");
        var library = new ProjectPrefabFiles(project);
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var sceneName = new AtomicReference<TextField>();
        var tabs = new AtomicReference<TabPane>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "listScenes" -> List.of(scene);
                                            case "configuredScenePlay", "glyphBanks", "documents" ->
                                                    Optional.empty();
                                            case "prefabs" -> library;
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var arenas =
                            new ArenasTab(
                                    context,
                                    context::child,
                                    session,
                                    Runnable::run,
                                    failure::set,
                                    ignored -> {});
                    var prefabs =
                            new PrefabsTab(
                                    context, context::child, session, Runnable::run, failure::set);
                    prefabs.onSourceChanged(arenas::refreshInstances);
                    var pane = new TabPane(arenas, prefabs);
                    tabs.set(pane);
                    context.attach(pane);
                    var stage = new Stage();
                    stage.setScene(new Scene(pane, 1000, 700));
                    stage.show();
                    return stage;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var tree = (ArenaHierarchy) window.getScene().lookup("#arena-hierarchy");
                        return tree != null
                                && !tree.getRoot().getChildren().isEmpty()
                                && tree.getRoot().getChildren().getFirst().getChildren().size()
                                        >= 2;
                    })) Thread.sleep(25);
            fx(() -> {
                var tree = (ArenaHierarchy) window.getScene().lookup("#arena-hierarchy");
                tree.selectFromSceneView(List.of(new SceneViewGeometry.Key("Arena", "root")));
                var name = (TextField) window.getScene().lookup("#inspected-name");
                sceneName.set(name);
                name.setText("Draft name");
                assertTrue(((Button) window.getScene().lookup("#inspector-apply")).isVisible());
                tabs.get().getSelectionModel().select(1);
                return null;
            });
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var tree = (TreeView<?>) window.getScene().lookup("#prefab-source-tree");
                        return tree != null && tree.getRoot() != null;
                    })) Thread.sleep(25);
            fx(() -> {
                ((TextField) window.getScene().lookup("#transform-x")).setText("12");
                ((Button) window.getScene().lookup("#inspector-apply")).fire();
                return null;
            });
            fx(() -> null);
            fx(() -> null);
            assertEquals(
                    12, library.open(library.list().getFirst()).load().getFirst().transform().x());
            assertEquals("Draft name", fx(() -> sceneName.get().getText()));
            assertEquals("Root", scene.load().getFirst().name());
            fx(() -> {
                tabs.get().getSelectionModel().select(0);
                return null;
            });
            fx(() -> null);
            assertEquals("Draft name", fx(() -> sceneName.get().getText()));
            assertNull(failure.get());
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void prefabReloadDoesNotRestoreStaleSelectionOrOverwriteANewerMove() throws Exception {
        var scene = ProjectSceneFiles.create(project, "Arena");
        scene.add(null, "root", "Root");
        scene.add("root", "child", "Child");
        var instance = scene.createPrefab("root", "Rig").getFirst();
        var actual = new ProjectPrefabFiles(project);
        var asset = instance.prefab().asset();
        var target = actual.open(asset);
        var entered = new AtomicReference<CountDownLatch>();
        var release = new AtomicReference<CountDownLatch>();
        var block = new AtomicBoolean();
        var wrapped =
                (GameObjectDocument)
                        Proxy.newProxyInstance(
                                GameObjectDocument.class.getClassLoader(),
                                new Class<?>[] {GameObjectDocument.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("bankOptions")
                                            && block.compareAndSet(true, false)) {
                                        entered.get().countDown();
                                        assertTrue(release.get().await(10, TimeUnit.SECONDS));
                                    }
                                    try {
                                        return method.invoke(target, args);
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var library =
                new ProjectPrefabLibrary() {
                    public List<EditorScene.Prefab> list() {
                        return actual.list();
                    }

                    public GameObjectDocument open(EditorScene.Prefab prefab) {
                        return wrapped;
                    }

                    public EditorScene.Prefab create(String name) {
                        return actual.create(name);
                    }

                    public List<String> remove(EditorScene.Prefab prefab) {
                        return actual.remove(prefab);
                    }
                };
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var worker = Executors.newCachedThreadPool();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "prefabs" -> library;
                                            case "glyphBanks" -> Optional.empty();
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var prefab =
                            new PrefabsTab(context, context::child, session, worker, failure::set);
                    var pane = new TabPane(prefab, new Tab("Other"));
                    context.attach(pane);
                    var stage = new Stage();
                    stage.setScene(new Scene(pane, 1000, 700));
                    stage.show();
                    return stage;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var tree = (TreeView<?>) window.getScene().lookup("#prefab-source-tree");
                        return tree != null && tree.getRoot() != null;
                    })) Thread.sleep(25);
            Thread.sleep(150);
            for (int phase = 0; phase < 2; phase++) {
                var before =
                        fx(() ->
                                ((TreeView<?>) window.getScene().lookup("#prefab-source-tree"))
                                        .getRoot());
                entered.set(new CountDownLatch(1));
                release.set(new CountDownLatch(1));
                fx(() -> {
                    var tabs = (TabPane) window.getScene().getRoot();
                    tabs.getSelectionModel().select(1);
                    block.set(true);
                    tabs.getSelectionModel().select(0);
                    return null;
                });
                assertTrue(entered.get().await(10, TimeUnit.SECONDS), "reload did not start");
                if (phase == 0) {
                    fx(() -> {
                        @SuppressWarnings("unchecked")
                        var tree =
                                (TreeView<EditorScene.GameObject>)
                                        window.getScene().lookup("#prefab-source-tree");
                        tree.getSelectionModel()
                                .clearAndSelect(
                                        tree.getRow(tree.getRoot().getChildren().getFirst()));
                        return null;
                    });
                } else {
                    fx(() -> {
                        @SuppressWarnings("unchecked")
                        var tree =
                                (TreeView<EditorScene.GameObject>)
                                        window.getScene().lookup("#prefab-source-tree");
                        tree.getSelectionModel().clearAndSelect(tree.getRow(tree.getRoot()));
                        var view = (PrefabView) window.getScene().lookup("#prefab-view");
                        var canvas = (SceneViewCanvas) view.getCenter();
                        canvas.setViewport(new SceneViewCanvas.Viewport(0, 0, 1));
                        var point =
                                canvas.localToScene(canvas.getWidth() / 2, canvas.getHeight() / 2);
                        Event.fireEvent(
                                canvas,
                                mouse(MouseEvent.MOUSE_PRESSED, point.getX(), point.getY(), true));
                        Event.fireEvent(
                                canvas,
                                mouse(
                                        MouseEvent.MOUSE_DRAGGED,
                                        point.getX() + 7,
                                        point.getY() + 9,
                                        true));
                        Event.fireEvent(
                                canvas,
                                mouse(
                                        MouseEvent.MOUSE_RELEASED,
                                        point.getX() + 7,
                                        point.getY() + 9,
                                        false));
                        return null;
                    });
                    deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (System.nanoTime() < deadline
                            && target.load().getFirst().transform().equals(Transform.IDENTITY))
                        Thread.sleep(25);
                    assertEquals(new Transform(7, 9), target.load().getFirst().transform());
                    deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (System.nanoTime() < deadline
                            && !fx(() ->
                                    ((TreeView<EditorScene.GameObject>)
                                                    window.getScene().lookup("#prefab-source-tree"))
                                            .getRoot()
                                            .getValue()
                                            .transform()
                                            .equals(new Transform(7, 9)))) Thread.sleep(25);
                }
                release.get().countDown();
                if (phase == 0) {
                    deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                    while (System.nanoTime() < deadline
                            && fx(() ->
                                    ((TreeView<?>) window.getScene().lookup("#prefab-source-tree"))
                                                    .getRoot()
                                            == before)) Thread.sleep(25);
                    assertNotSame(
                            before,
                            fx(() ->
                                    ((TreeView<?>) window.getScene().lookup("#prefab-source-tree"))
                                            .getRoot()));
                    fx(() -> {
                        @SuppressWarnings("unchecked")
                        var tree =
                                (TreeView<EditorScene.GameObject>)
                                        window.getScene().lookup("#prefab-source-tree");
                        assertEquals(
                                "child",
                                tree.getSelectionModel().getSelectedItem().getValue().id());
                        return null;
                    });
                } else {
                    Thread.sleep(150);
                    fx(() -> {
                        @SuppressWarnings("unchecked")
                        var tree =
                                (TreeView<EditorScene.GameObject>)
                                        window.getScene().lookup("#prefab-source-tree");
                        assertEquals(new Transform(7, 9), tree.getRoot().getValue().transform());
                        return null;
                    });
                }
                assertNull(failure.get());
            }
        } finally {
            if (release.get() != null) release.get().countDown();
            fx(() -> {
                window.close();
                return null;
            });
            worker.shutdownNow();
        }
    }

    @Test
    void tilemapHierarchyPanelPaintsAndSharesSceneHistory() throws Exception {
        var originalPositionField = new AtomicReference<TextField>();
        var holdWork = new AtomicBoolean();
        var rejectNext = new AtomicBoolean();
        var failTileWrite = new AtomicBoolean();
        var failAfterTileWrite = new AtomicBoolean();
        var failAfterRestore = new AtomicBoolean();
        var heldWork = new LinkedBlockingDeque<Runnable>();
        Executor worker =
                task -> {
                    if (rejectNext.getAndSet(false))
                        throw new RejectedExecutionException("injected dispatch failure");
                    if (holdWork.get()) heldWork.add(task);
                    else task.run();
                };
        var document = ProjectSceneFiles.create(project, "A");
        document.add(null, "robot", "Robot");
        var bankId = UUID.randomUUID();
        Files.createDirectories(project.resolve("assets/.prometeu"));
        Files.createDirectories(project.resolve("assets/bank"));
        Files.writeString(
                project.resolve("assets/.prometeu/index.json"),
                "{\"assets\":[{\"asset_uuid\":\"" + bankId + "\",\"root\":\"bank\"}]}");
        Files.writeString(
                project.resolve("assets/bank/asset.json"),
                "{\"asset_uuid\":\"" + bankId + "\",\"type\":\"glyph_bank\"}");
        var map = new SceneTilemap(UUID.randomUUID(), "Map", bankId, 8, 0, 0, 0, 1, 1, List.of());
        document.replaceTilemaps(List.of(), List.of(map));
        var bank =
                new Bank(
                        AssetReference.forRelativeAssetRoot("bank"),
                        "Bank",
                        project.resolve("assets/bank"),
                        8,
                        1,
                        64,
                        true);
        var entry = new Entry("wall", 0, "wall.png", "", "", "Wall");
        var palette =
                new Palette(
                        "palette",
                        "Palette",
                        List.of(0xff0000ffL, 0x00ff00ffL),
                        true,
                        true,
                        "",
                        List.of());
        var glyphs =
                (GlyphBanks)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {GlyphBanks.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "list" -> List.of(bank);
                                            case "entries" -> {
                                                assertEquals(bank.reference(), args[0]);
                                                yield List.of(entry);
                                            }
                                            case "palettes" -> List.of(palette);
                                            case "positionsPixels" ->
                                                    Map.of("wall", new GlyphBanks.Point(16, 8));
                                            case "publishedPixels" -> new Tile(8, 8, new int[64]);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var interceptedScene =
                (EditorScene)
                        Proxy.newProxyInstance(
                                EditorScene.class.getClassLoader(),
                                new Class<?>[] {EditorScene.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("history"))
                                        return new DocumentHistory((EditorScene) proxy);
                                    if (method.getName().equals("replaceTilemaps")
                                            && failTileWrite.getAndSet(false))
                                        throw new IllegalStateException("injected before write");
                                    try {
                                        var result = method.invoke(document, args);
                                        if (method.getName().equals("replaceTilemaps")
                                                && failAfterTileWrite.getAndSet(false))
                                            throw new IllegalStateException("injected after write");
                                        if (method.getName().equals("restoreChange")
                                                && failAfterRestore.getAndSet(false))
                                            throw new IllegalStateException("injected after undo");
                                        return result;
                                    } catch (InvocationTargetException exception) {
                                        throw exception.getCause();
                                    }
                                });
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "listScenes" -> List.of(interceptedScene);
                                            case "configuredScenePlay", "documents" ->
                                                    Optional.empty();
                                            case "glyphBanks" -> Optional.of(glyphs);
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var tab =
                            new ArenasTab(
                                    context,
                                    context::child,
                                    session,
                                    worker,
                                    failure::set,
                                    ignored -> {});
                    var stage = new Stage();
                    stage.setScene(new Scene(new TabPane(tab), 1000, 700));
                    stage.show();
                    return stage;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var tree = (ArenaHierarchy) window.getScene().lookup("#arena-hierarchy");
                        return tree != null
                                && !tree.getRoot().getChildren().isEmpty()
                                && tree.getRoot().getChildren().getFirst().getChildren().stream()
                                        .anyMatch(i -> "Tilemaps".equals(i.getValue()));
                    })) Thread.sleep(25);
            fx(() -> {
                var tree = (ArenaHierarchy) window.getScene().lookup("#arena-hierarchy");
                var scene = tree.getRoot().getChildren().getFirst();
                scene.setExpanded(true);
                var branch =
                        scene.getChildren().stream()
                                .filter(i -> "Tilemaps".equals(i.getValue()))
                                .findFirst()
                                .orElseThrow();
                branch.setExpanded(true);
                tree.getSelectionModel().select(branch.getChildren().getFirst());
                return null;
            });
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var box = (ListView<?>) window.getScene().lookup("#tilemap-palette");
                        return box != null && !box.getItems().isEmpty();
                    })) Thread.sleep(25);
            fx(() -> {
                assertNull(window.getScene().lookup("#tilemap-tiles-title"));
                assertNotNull(window.getScene().lookup("#tilemap-x-axis"));
                assertNotNull(window.getScene().lookup("#tilemap-y-axis"));
                assertNotNull(window.getScene().lookup("#tilemap-x-steps"));
                assertNull(window.getScene().lookup("#tilemap-bank"));
                var apply = (Button) window.getScene().lookup("#tilemap-apply");
                var coordinate = (TextField) window.getScene().lookup("#tilemap-x");
                assertFalse(apply.isVisible());
                coordinate.setText("1");
                assertTrue(apply.isVisible());
                assertFalse(apply.isDisabled());
                coordinate.setText("invalid");
                assertTrue(apply.isDisabled());
                coordinate.setText("0");
                assertFalse(apply.isVisible());
                coordinate.setText("1");
                originalPositionField.set(coordinate);
                assertNotNull(
                        ((ToggleButton) window.getScene().lookup("#tilemap-flip-x")).getGraphic());
                assertNotNull(
                        ((ToggleButton) window.getScene().lookup("#tilemap-fill")).getTooltip());
                var toolbar = (ToolBar) window.getScene().lookup("#scene-view-toolbar");
                var commands = (HBox) window.getScene().lookup("#tilemap-commands");
                assertTrue(toolbar.getItems().contains(commands));
                assertTrue(commands.getChildren().getFirst() instanceof Separator);
                assertTrue(
                        commands.getChildren()
                                .contains(window.getScene().lookup("#tilemap-brush")));
                assertNull(window.getScene().lookup("#scene-view-objects"));
                @SuppressWarnings("unchecked")
                var box = (ListView<Palette>) window.getScene().lookup("#tilemap-palette");
                window.getScene().getRoot().applyCss();
                window.getScene().getRoot().layout();
                var sections = (SplitPane) window.getScene().lookup("#tilemap-palette-sections");
                assertEquals(Orientation.VERTICAL, sections.getOrientation());
                assertSame(
                        window.getScene().lookup("#tilemap-tiles"), sections.getItems().getFirst());
                assertSame(box, sections.getItems().getLast());
                var swatches = (FlowPane) box.lookup("#tilemap-palette-swatches");
                assertNotNull(swatches);
                assertEquals(2, swatches.getChildren().size());
                var tile = (ToggleButton) window.getScene().lookup("#tilemap-tile-wall");
                assertNotNull(tile);
                assertEquals(80, tile.getLayoutX());
                assertEquals(40, tile.getLayoutY());
                assertNotNull(((ImageView) tile.getGraphic()).getImage());
                assertNull(box.getSelectionModel().getSelectedItem());
                box.getSelectionModel().select(palette);
                tile.fire();
                return null;
            });
            fx(() -> null);
            fx(() -> {
                var panel = (SceneViewPanel) window.getScene().lookup("#scene-view");
                var canvas =
                        (SceneViewCanvas) ((StackPane) panel.getCenter()).getChildren().getFirst();
                canvas.setViewport(new SceneViewCanvas.Viewport(0, 0, 1));
                double x = canvas.getWidth() / 2 + 17, y = canvas.getHeight() / 2 + 17;
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_PRESSED, x, y, true));
                Event.fireEvent(canvas, mouse(MouseEvent.MOUSE_RELEASED, x, y, false));
                return null;
            });
            fx(() -> null);
            assertEquals(1, document.authoredTilemaps().getFirst().cells().size());
            fx(() -> {
                ((ArenaHierarchy) window.getScene().lookup("#arena-hierarchy")).history(false);
                return null;
            });
            fx(() -> null);
            assertTrue(document.authoredTilemaps().getFirst().cells().isEmpty());
            fx(() -> {
                ((ArenaHierarchy) window.getScene().lookup("#arena-hierarchy")).history(true);
                return null;
            });
            fx(() -> null);
            assertEquals(1, document.authoredTilemaps().getFirst().cells().size());
            assertNull(failure.get());
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }

    @Test
    void hierarchyMovesParentAndChildOnceAndSharesHistory() throws Exception {
        var holdWork = new AtomicBoolean();
        var rejectNext = new AtomicBoolean();
        var failAfterMove = new AtomicBoolean();
        var failEvidence = new AtomicBoolean();
        var failEvidenceAfterMove = new AtomicBoolean();
        var heldWork = new LinkedBlockingDeque<Runnable>();
        Executor worker =
                task -> {
                    if (rejectNext.getAndSet(false))
                        throw new RejectedExecutionException("injected");
                    if (holdWork.get()) heldWork.add(task);
                    else task.run();
                };
        var document = ProjectSceneFiles.create(project, "A");
        document.add(null, "parent", "Parent");
        document.add("parent", "child", "Child");
        var interceptedScene =
                (EditorScene)
                        Proxy.newProxyInstance(
                                EditorScene.class.getClassLoader(),
                                new Class<?>[] {EditorScene.class},
                                (proxy, method, args) -> {
                                    try {
                                        if (failEvidence.get()
                                                && (method.getName().equals("isPositionTransition")
                                                        || method.getName().equals("composition")))
                                            throw new IllegalStateException("evidence unavailable");
                                        var result = method.invoke(document, args);
                                        if (method.getName().equals("movePositions")
                                                && failAfterMove.getAndSet(false)) {
                                            if (failEvidenceAfterMove.getAndSet(false))
                                                failEvidence.set(true);
                                            throw new IllegalStateException(
                                                    "injected after movement");
                                        }
                                        return result;
                                    } catch (InvocationTargetException failure) {
                                        throw failure.getCause();
                                    }
                                });
        var state = new AtomicReference<>(ProjectLocalStudioState.defaults());
        var failure = new AtomicReference<Throwable>();
        var session =
                (ProjectSession)
                        Proxy.newProxyInstance(
                                ProjectSession.class.getClassLoader(),
                                new Class<?>[] {ProjectSession.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "projectLocalStudioState" -> state.get();
                                            case "replaceProjectLocalStudioState" -> {
                                                state.set((ProjectLocalStudioState) args[0]);
                                                yield null;
                                            }
                                            case "saveProjectLocalStudioState" -> null;
                                            case "listScenes" -> List.of(interceptedScene);
                                            case "configuredScenePlay", "glyphBanks", "documents" ->
                                                    Optional.empty();
                                            default ->
                                                    throw new UnsupportedOperationException(
                                                            method.getName());
                                        });
        var window =
                fx(() -> {
                    var context =
                            new AppearanceContext(
                                    PresentationSettings.defaults(Locale.ENGLISH),
                                    Messages.load(message -> fail(message)),
                                    FontResources.load(message -> fail(message)),
                                    ignored -> {});
                    var tab =
                            new ArenasTab(
                                    context,
                                    context::child,
                                    session,
                                    worker,
                                    failure::set,
                                    ignored -> {});
                    var result = new Stage();
                    result.setScene(new Scene(new TabPane(tab), 1000, 700));
                    result.show();
                    return result;
                });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline
                    && !fx(() -> {
                        var tree = (ArenaHierarchy) window.getScene().lookup("#arena-hierarchy");
                        return tree != null
                                && !tree.getRoot().getChildren().isEmpty()
                                && tree.getRoot().getChildren().getFirst().getChildren().size()
                                        >= 2;
                    })) Thread.sleep(25);
            while (System.nanoTime() < deadline
                    && !fx(() ->
                            "A"
                                    .equals(
                                            ((SceneViewPanel)
                                                            window.getScene().lookup("#scene-view"))
                                                    .activeScene()))) Thread.sleep(25);
            fx(() -> {
                var panel = (SceneViewPanel) window.getScene().lookup("#scene-view");
                panel.select(
                        List.of(
                                new SceneViewGeometry.Key("A", "parent"),
                                new SceneViewGeometry.Key("A", "child")));
                var canvas =
                        (SceneViewCanvas) ((StackPane) panel.getCenter()).getChildren().getFirst();
                canvas.setScene("A", Set.of("A"), 1, List.of());
                canvas.setWorldPositions(
                        Map.of(
                                new SceneViewGeometry.Key("A", "parent"),
                                new long[] {0, 0},
                                new SceneViewGeometry.Key("A", "child"),
                                new long[] {0, 0}));
                canvas.setSelection(
                        List.of(
                                new SceneViewGeometry.Key("A", "parent"),
                                new SceneViewGeometry.Key("A", "child")));
                canvas.setViewport(new SceneViewCanvas.Viewport(0, 0, 1));
                return null;
            });
            fx(() -> {
                var tree = (ArenaHierarchy) window.getScene().lookup("#arena-hierarchy");
                tree.moveFromSceneView(
                        new SceneViewCanvas.Move(
                                List.of(
                                        new SceneViewGeometry.Key("A", "parent"),
                                        new SceneViewGeometry.Key("A", "child")),
                                6,
                                8));
                return null;
            });
            fx(() -> null);
            assertEquals(new Transform(6, 8), document.load().getFirst().transform());
            assertEquals(
                    EditorScene.Transform.IDENTITY,
                    document.load().getFirst().children().getFirst().transform());
            fx(() -> {
                ((ArenaHierarchy) window.getScene().lookup("#arena-hierarchy")).history(false);
                return null;
            });
            fx(() -> null);
            assertEquals(EditorScene.Transform.IDENTITY, document.load().getFirst().transform());
            fx(() -> {
                ((ArenaHierarchy) window.getScene().lookup("#arena-hierarchy")).history(true);
                return null;
            });
            fx(() -> null);
            assertEquals(new Transform(6, 8), document.load().getFirst().transform());
            assertNull(failure.get());
        } finally {
            fx(() -> {
                window.close();
                return null;
            });
        }
    }
}
