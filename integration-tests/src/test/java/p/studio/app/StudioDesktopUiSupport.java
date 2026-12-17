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

class StudioDesktopUiSupport {
    static Stage settings()throws Exception {return fx(()->(Stage)Window.getWindows().stream().filter(w->w.isShowing()&&w.getScene().lookup("#settings-dialog")!=null).findFirst().orElseThrow());}

    static void foreground(Stage stage)throws Exception {
        for(int attempt=0;attempt<3;attempt++) {
            if(fx(stage::isFocused))return;
            fx(()->{stage.toFront();stage.requestFocus();return null;});
            Thread.sleep(150);
            if(fx(stage::isFocused))return;
            StudioDesktopRobotSupport.focus(stage);
        }
        long focusDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!fx(stage::isFocused) && System.nanoTime() < focusDeadline) Thread.sleep(100);
        assertTrue(fx(stage::isFocused),"Desktop qualification requires the project window in the foreground");
    }

    static Stage chatDialog(String id)throws Exception {return fx(()->(Stage)Window.getWindows().stream().filter(w->w.isShowing()&&w.getScene().lookup("#"+id)!=null).findFirst().orElseThrow());}

    static void writeInspectorProbes(Path root) throws Exception {
        var lights = Files.createDirectories(root.resolve("src/lights"));
        Files.writeString(lights.resolve("main.pbs"), """
                [Behaviour(name="BlinkLight")]
                rom BlinkLightDef {
                    [Field(name="halfPeriodTicks")]
                    [Range(min=1, max=60)]
                    [Stepper]
                    [Tip(code="blink.tip", text="Time between changes")]
                    [Label(code="blink.ticks", text="Ticks per change")]
                    halfPeriod: int = 30;
                }
                """);
        var menu = Files.createDirectories(root.resolve("src/menu"));
        Files.writeString(menu.resolve("main.pbs"), "[Behaviour(name=\"TitleMenu\")] rom TitleMenuDef {}");
    }

    static ProjectReference copyPongForConsultation(ProjectCatalogService catalog) throws Exception {
        var sample = GameProjectFixture.sample("pong");
        var copy = catalog.projectsRoot().resolve("pong");
        GameProjectFixture.copy(sample, copy);
        return catalog.openProject(copy);
    }

    static boolean visibleInWindow(Node node) {
        if (node == null || node.getScene() == null || node.getScene().getWindow() == null
                || !node.getScene().getWindow().isShowing() || node.getBoundsInLocal().isEmpty()) {
            return false;
        }
        var bounds = node.localToScene(node.getBoundsInLocal());
        for (Node ancestor = node; ancestor != null; ancestor = ancestor.getParent()) {
            if (!ancestor.isVisible() || ancestor.getOpacity() <= 0) {
                return false;
            }
            var clip = ancestor.getClip();
            if (clip != null && !bounds.intersects(ancestor.localToScene(clip.getBoundsInParent()))) {
                return false;
            }
        }
        return true;
    }

    static ContextMenu openContextMenu(Node owner) {
        double x = Math.min(24, owner.getLayoutBounds().getWidth() / 2);
        double y = owner.getLayoutBounds().getHeight() / 2;
        var point = owner.localToScreen(x, y);
        owner.fireEvent(new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                x, y, point.getX(), point.getY(), false, new PickResult(owner, x, y)));
        var menu = Window.getWindows().stream().filter(ContextMenu.class::isInstance)
                .map(ContextMenu.class::cast).filter(ContextMenu::isShowing).findFirst().orElseThrow();
        menu.getScene().getRoot().applyCss();
        return menu;
    }

    static void capture(Window stage,String name)throws Exception {
        Thread.sleep(120);
        fx(()->{
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            writeCapture(stage, name, stage.getScene().snapshot(null));
            return null;
        });
    }

    static void writeCapture(Window stage, String name, javafx.scene.image.WritableImage image) throws Exception {
        var output = new java.awt.image.BufferedImage((int) image.getWidth(), (int) image.getHeight(),
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < output.getHeight(); y++) {
            for (int x = 0; x < output.getWidth(); x++) {
                output.setRGB(x, y, image.getPixelReader().getArgb(x, y));
            }
        }
        Path directory = Path.of(System.getProperty("studio.test.projectsCaptures"));
        Files.createDirectories(directory);
        javax.imageio.ImageIO.write(output, "png", directory.resolve(name + ".png").toFile());
        Files.writeString(directory.resolve(name + ".txt"), "os=" + System.getProperty("os.name")
                + "\njava=" + System.getProperty("java.version") + "\noutputScale=" + stage.getOutputScaleX()
                + "x" + stage.getOutputScaleY() + "\nscene=" + image.getWidth() + "x" + image.getHeight() + "\n");
    }
    static void assertCentralToolbar(javafx.scene.Scene scene, boolean hasTabs) {
        var canvas = scene.lookup("#code-canvas");
        var toolbar = canvas.lookup(".code-document-toolbar");
        assertNotNull(toolbar);
        assertSame(scene.lookup("#code-command-bar"), toolbar.lookup("#code-command-bar"));
        assertEquals(1, scene.getRoot().lookupAll("#code-command-bar").size());
        assertNull(scene.lookup("#code-document-location"));
        assertNull(toolbar.lookup("#code-document-overflow"));
        assertEquals(!hasTabs, toolbar.lookup("#code-reveal-source").isDisabled());
    }

    static void chatAction(Stage stage,String id)throws Exception {
        fx(()->{var menu=(MenuButton)stage.getScene().lookup("#ai-chat-actions");
            assertFalse(menu.isDisabled());var item=menu.getItems().stream().filter(i->id.equals(i.getId())).findFirst().orElseThrow();
            assertFalse(item.isDisable());item.fire();return null;});
    }

}
