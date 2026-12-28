package p.studio.ui.javafx.arenas;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Slider;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import p.studio.api.project.EditorScene;
import p.studio.api.project.EditorScene.Transform;
import p.studio.api.project.ProjectLocalStudioState;
import p.studio.api.session.ProjectSession;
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
                                            case "configuredScenePlay", "glyphBanks" ->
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
                    && fx(() -> window.getScene().lookup("#scene-active-B") == null))
                Thread.sleep(25);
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
                                            case "configuredScenePlay", "glyphBanks" ->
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
    void hierarchyMovesParentAndChildOnceAndSharesHistory() throws Exception {
        var document = ProjectSceneFiles.create(project, "A");
        document.add(null, "parent", "Parent");
        document.add("parent", "child", "Child");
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
                                            case "configuredScenePlay", "glyphBanks" ->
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
                    && !fx(() -> {
                        var tree = (ArenaHierarchy) window.getScene().lookup("#arena-hierarchy");
                        return tree != null
                                && !tree.getRoot().getChildren().isEmpty()
                                && tree.getRoot().getChildren().getFirst().getChildren().size()
                                        >= 2;
                    })) Thread.sleep(25);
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
                var tree = (ArenaHierarchy) window.getScene().lookup("#arena-hierarchy");
                tree.selectFromSceneView(List.of(new SceneViewGeometry.Key("A", "parent")));
                var name = (TextField) window.getScene().lookup("#inspected-name");
                assertNotNull(name);
                name.setText("New name");
                ((Button) window.getScene().lookup("#inspector-apply")).fire();
                return null;
            });
            fx(() -> null);
            assertEquals("New name", document.load().getFirst().name());
            fx(() -> {
                ((ArenaHierarchy) window.getScene().lookup("#arena-hierarchy")).history(false);
                return null;
            });
            fx(() -> null);
            assertEquals("Parent", document.load().getFirst().name());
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
