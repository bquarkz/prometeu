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

class StudioDesktopEditorSupport {
    static List<String> codeStylesAt(Node editor, int offset) throws Exception {
        var styles = (Collection<?>) editor.getClass().getMethod("getStyleOfChar", int.class).invoke(editor, offset);
        return styles.stream().map(String.class::cast).toList();
    }

    static double editorScrollY(Node editor) throws Exception {
        return (Double) editorCall(editor, "getEstimatedScrollY");
    }

    static Node openAuthoringDocument(Stage stage, TreeView<?> files, String name) throws Exception {
        openDocumentLeaf(files, name);
        await(() -> fx(() -> openDocumentTabs(stage) != null
                && openDocumentTabs(stage).getSelectionModel().getSelectedItem().getText().equals(name)));
        return fx(() -> activeDocumentEditor(stage));
    }

    static Tab documentTab(Stage stage, String name) {
        return openDocumentTabs(stage).getTabs().stream().filter(tab -> name.equals(tab.getText())).findFirst().orElseThrow();
    }

    static List<String> documentTabNames(Stage stage) {
        return openDocumentTabs(stage).getTabs().stream().map(Tab::getText).toList();
    }

    static void beginDraftSave(Stage stage, String command) {
        Platform.runLater(() -> ((Button) stage.getScene().lookup("#" + command)).fire());
    }

    static Stage draftDestinationDialog() {
        return Window.getWindows().stream().filter(window -> window.isShowing() && window.getScene() != null
                        && window.getScene().lookup("#code-document-save-as-dialog") != null)
                .map(Stage.class::cast).findFirst().orElse(null);
    }

    static void answerDraftDestination(String path) throws Exception {
        await(() -> fx(() -> draftDestinationDialog() != null));
        var dialog = fx(StudioDesktopEditorSupport::draftDestinationDialog);
        if (path == null) {
            fire(dialog, "code-document-save-as-cancel");
        } else {
            fx(() -> {
                ((TextField) dialog.getScene().lookup(".text-field")).setText(path);
                return null;
            });
            fire(dialog, "code-document-save-as-confirm");
        }
    }

    static boolean recoveryCheckpointConfirmed(Harness h) throws Exception {
        return fx(() -> h.stage.getScene().lookup("#code-document-recovery-status") instanceof Label status
                && status.getAccessibleText().equals("Recovery checkpoint confirmed"));
    }

    static void assertCloseDrafts(String expected) throws Exception {
        await(() -> fx(() -> documentCloseDialog() != null));
        fx(() -> {
            var pane = (DialogPane) documentCloseDialog().getScene().lookup("#code-document-close-dialog");
            assertEquals(expected, pane.getContentText());
            return null;
        });
    }

    static void verifyAuthoringEditor(Harness h, Node editor, String original) throws Exception {
        await(() -> fx(() -> guideColumns(editor, 3).size() == 2));
        double gutterX = fx(() -> {
            assertEquals(List.of(0, 1, 2, 2, 2, 2, 3), java.util.stream.IntStream.rangeClosed(1, 7)
                    .mapToObj(line -> guideColumns(editor, line).size()).toList());
            var number = authoringLineNumber(editor, 3);
            assertNotNull(number);
            var gutter = number.getParent();
            var lane = (Region) gutter.lookup(".code-editor-indicator-lane");
            var canvas = (Canvas) editor.lookup(".code-editor-indent-guides");
            assertFalse(canvas.isManaged());
            assertTrue(canvas.isMouseTransparent());
            assertFalse(lane.isFocusTraversable());
            assertTrue(lane.getWidth() > number.getFont().getSize());
            var gutterRight = gutter.localToScene(gutter.getBoundsInLocal()).getMaxX();
            var laneRight = lane.localToScene(lane.getBoundsInLocal()).getMaxX();
            assertTrue(gutterRight > laneRight + number.getFont().getSize() / 2);
            return gutter.localToScene(0, 0).getX();
        });
        capture(h.stage, "authoring-editor-dark");
        verifyColumnZeroCaret(h.stage, editor, "code-usages-caret-column-zero-dark");
        verifyIndentGuideAlignment(editor, original.indexOf("second"), "initial layout");

        var unscrolled = fx(() -> guideColumns(editor, 3));
        fx(() -> {
            editor.getClass().getMethod("scrollXToPixel", double.class).invoke(editor, 12.);
            return null;
        });
        await(() -> fx(() -> {
            var columns = guideColumns(editor, 3);
            return columns.size() == 2 && columns.getFirst() <= unscrolled.getFirst() - 10;
        }));
        verifyIndentGuideAlignment(editor, original.indexOf("second"), "after horizontal scroll");
        double gutterEdge = fx(() -> {
            var gutter = authoringLineNumber(editor, 3).getParent();
            var canvas = (Canvas) editor.lookup(".code-editor-indent-guides");
            return canvas.sceneToLocal(gutter.localToScene(gutter.getBoundsInLocal())).getMaxX();
        });
        fx(() -> {
            editor.getClass().getMethod("scrollXToPixel", double.class)
                    .invoke(editor, unscrolled.getFirst() - gutterEdge + 3);
            return null;
        });
        await(() -> fx(() -> {
            var columns = guideColumns(editor, 3);
            return columns.size() == 1 && columns.getFirst() >= gutterEdge;
        }));
        fx(() -> {
            var gutter = authoringLineNumber(editor, 3).getParent();
            assertEquals(gutterX, gutter.localToScene(0, 0).getX(), 1);
            editor.getClass().getMethod("scrollXToPixel", double.class).invoke(editor, 0.);
            editor.getClass().getMethod("scrollYToPixel", double.class).invoke(editor, 480.);
            return null;
        });
        await(() -> fx(() -> editorScrollY(editor) > 400
                && guideColumns(editor, (Integer) editorCall(editor, "firstVisibleParToAllParIndex") + 2).size() == 2));
        fx(() -> {
            editor.getClass().getMethod("scrollYToPixel", double.class).invoke(editor, 0.);
            scrollCodeFont(editor, 40);
            return null;
        });
        await(() -> fx(() -> {
            var columns = guideColumns(editor, 3);
            return columns.size() == 2 && columns.getLast() > unscrolled.getLast() + 4;
        }));
        changeFilesAppearance(h, Theme.LIGHT, 1.25);
        await(() -> fx(() -> guideColumns(editor, 7).size() == 3));
        capture(h.stage, "authoring-editor-light-125");
        verifyColumnZeroCaret(h.stage, editor, "code-usages-caret-column-zero-light");
        verifyIndentGuideAlignment(editor, original.indexOf("second"), "zoomed light layout");

        foreground(h.stage);
        int insertion = original.indexOf('\n', original.indexOf("mixed"));
        String prefix = " \t    ";
        var typed = new StringBuilder(original).insert(insertion, 'x');
        var indented = new StringBuilder(typed).insert(insertion + 1, "\n" + prefix);
        var trailing = new StringBuilder(indented).insert(insertion + 2 + prefix.length(), 'z');
        fx(() -> {
            editor.requestFocus();
            selectEditorRange(editor, insertion, insertion);
            return null;
        });
        await(() -> fx(() -> editor == h.stage.getScene().getFocusOwner()));
        var robot = fx(javafx.scene.robot.Robot::new);
        typeControllerInput(editor, robot, KeyCode.X, typed.toString());
        typeControllerInput(editor, robot, KeyCode.ENTER, indented.toString());
        typeControllerInput(editor, robot, KeyCode.Z, trailing.toString());
        fx(() -> {
            editorCall(editor, "undo");
            assertEquals(indented.toString(), editorText(editor));
            editorCall(editor, "undo");
            assertEquals(typed.toString(), editorText(editor));
            editorCall(editor, "undo");
            assertEquals(original, editorText(editor));

            int partial = original.indexOf("    first") + 2;
            selectEditorRange(editor, partial, partial);
            pressEditorEnter(editor);
            assertEquals(new StringBuilder(original).insert(partial, "\n  ").toString(), editorText(editor));
            editorCall(editor, "undo");
            assertEquals(original, editorText(editor));

            int start = original.indexOf("second");
            int end = original.indexOf("with tab") + 4;
            var expected = original.substring(0, start) + "\n        " + original.substring(end);
            for (boolean reversed : List.of(false, true)) {
                selectEditorRange(editor, reversed ? end : start, reversed ? start : end);
                pressEditorEnter(editor);
                assertEquals(expected, editorText(editor));
                assertEquals(start + 9, editorCall(editor, "getCaretPosition"));
                editorCall(editor, "undo");
                assertEquals(original, editorText(editor));
            }
            return null;
        });
    }

    static void verifyColumnZeroCaret(Stage stage, Node editor, String captureName) throws Exception {
        foreground(stage);
        var robot = fx(javafx.scene.robot.Robot::new);
        await(() -> fx(() -> visibleInWindow(editor) && !editor.isDisabled()
                && definitionClickBounds(editor, 0).isPresent()));
        fx(() -> {
            var firstGlyph = definitionClickBounds(editor, 0).orElseThrow();
            robot.mouseMove(firstGlyph.getMinX() + firstGlyph.getWidth() / 4, firstGlyph.getCenterY());
            robot.mouseClick(MouseButton.PRIMARY);
            return null;
        });
        await(() -> fx(() -> {
            var caret = editor.lookup(".caret");
            return editor.isFocused() && hasCollapsedCaretAt(editor, 0) && caret != null && caret.isVisible();
        }));
        fx(() -> {
            var caret = (javafx.scene.shape.Shape) editor.lookup(".caret");
            var bounds = caret.localToScreen(caret.getBoundsInLocal());
            var flowLeft = caret.getParent().localToScreen(0, 0).getX();
            var glyph = definitionClickBounds(editor, 0).orElseThrow();
            assertEquals(3, caret.getStrokeWidth(), .01);
            assertTrue(bounds.getWidth() >= 3, () -> "Caret bounds " + bounds);
            assertTrue(bounds.getMinX() > flowLeft, () -> "Caret " + bounds + " crosses text-flow edge " + flowLeft);
            assertEquals(glyph.getMinX(), bounds.getCenterX(), 1.01);
            for (Node ancestor = caret; ancestor != null; ancestor = ancestor.getParent()) {
                var clip = ancestor.getClip();
                if (clip != null) {
                    var clipBounds = ancestor.localToScreen(clip.getBoundsInParent());
                    assertTrue(bounds.getMinX() >= clipBounds.getMinX() && bounds.getMaxX() <= clipBounds.getMaxX(),
                            () -> "Caret " + bounds + " crosses horizontal clip " + clipBounds);
                }
            }
            var gutter = authoringLineNumber(editor, 1).getParent();
            var gutterBounds = gutter.localToScreen(gutter.getBoundsInLocal());
            assertTrue(bounds.getMinX() > gutterBounds.getMaxX());
            var crop = robot.getScreenCapture(null, gutterBounds.getMinX(), Math.floor(bounds.getMinY() - 3),
                    Math.ceil(glyph.getMaxX() - gutterBounds.getMinX() + 85), Math.ceil(bounds.getHeight() + 18), false);
            writeCapture(stage, captureName, crop);
            return null;
        });
    }

    static void verifyIndentGuideAlignment(Node editor, int firstNonSpace, String phase) throws Exception {
        var observed = new AtomicReference<>("code glyph or guides unavailable");
        var firstMismatch = new AtomicReference<String>();
        try {
            await(() -> fx(() -> {
                var canvas = (Canvas) editor.lookup(".code-editor-indent-guides");
                var glyph = definitionClickBounds(editor, firstNonSpace).orElse(null);
                var columns = guideColumns(editor, 3);
                if (canvas == null || glyph == null || columns.isEmpty()) {
                    observed.set("code glyph or guides unavailable, guide columns=" + columns);
                    return false;
                }
                var edge = canvas.screenToLocal(glyph.getMinX(), glyph.getCenterY()).getX();
                observed.set("glyph edge=" + edge + ", guide columns=" + columns);
                boolean aligned = Math.abs(edge - columns.getLast()) <= 2;
                if (!aligned) firstMismatch.compareAndSet(null, observed.get());
                return aligned;
            }));
        } catch (AssertionError timeout) {
            throw new AssertionError("Indentation guide alignment " + phase + " did not settle: " + observed.get(), timeout);
        }
        if (firstMismatch.get() != null) {
            System.out.println("Indentation guide alignment " + phase + " settled from "
                    + firstMismatch.get() + " to " + observed.get());
        }
    }

    static void pressEditorEnter(Node editor) {
        editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
    }

    static Label authoringLineNumber(Node editor, int line) {
        return editor.lookupAll(".lineno").stream().filter(Label.class::isInstance).map(Label.class::cast)
                .filter(number -> number.getText().strip().equals(Integer.toString(line))).findFirst().orElse(null);
    }

    static List<Integer> guideColumns(Node editor, int line) {
        var number = authoringLineNumber(editor, line);
        var canvas = (Canvas) editor.lookup(".code-editor-indent-guides");
        if (number == null || canvas == null || canvas.getWidth() == 0 || canvas.getHeight() == 0) {
            return List.of();
        }
        var position = canvas.sceneToLocal(number.localToScene(number.getBoundsInLocal()));
        int y = (int) position.getCenterY();
        if (y < 0 || y >= canvas.getHeight()) {
            return List.of();
        }
        var parameters = new SnapshotParameters();
        parameters.setFill(Color.TRANSPARENT);
        var image = canvas.snapshot(parameters, null);
        var pixels = image.getPixelReader();
        var columns = new ArrayList<Integer>();
        boolean previous = false;
        for (int x = 0; x < (int) image.getWidth(); x++) {
            boolean painted = pixels.getArgb(x, y) >>> 24 > 4;
            if (painted && !previous) {
                columns.add(x);
            }
            previous = painted;
        }
        return columns;
    }

    static void answerDocumentClose(String choice) throws Exception {
        await(() -> fx(() -> documentCloseDialog() != null));
        var dialog = fx(StudioDesktopEditorSupport::documentCloseDialog);
        fire(dialog, "code-document-close-" + choice);
    }

    static Stage documentCloseDialog() {
        return Window.getWindows().stream().filter(window -> window.isShowing() && window.getScene() != null
                        && window.getScene().lookup("#code-document-close-dialog") != null)
                .map(Stage.class::cast).findFirst().orElse(null);
    }

    static void discardDocumentsForTeardown(Harness h) throws Exception {
        if (fx(h.window::projectSession) == null) {
            return;
        }
        fx(() -> {
            if (documentCloseDialog() == null) {
                h.window.requestCloseProject();
            }
            var dialog = documentCloseDialog();
            if (dialog != null) {
                ((Button) dialog.getScene().lookup("#code-document-close-discard")).fire();
            }
            return null;
        });
        await(() -> fx(() -> h.window.projectSession() == null));
    }

    static boolean hasCollapsedCaretAt(Node editor, int offset) throws Exception {
        return (Integer) editorCall(editor, "getAnchor") == offset
                && (Integer) editorCall(editor, "getCaretPosition") == offset;
    }

    @SuppressWarnings("unchecked")
    static Optional<Bounds> definitionClickBounds(Node editor, int offset) throws Exception {
        return (Optional<Bounds>) editor.getClass().getMethod("getCharacterBoundsOnScreen", int.class, int.class)
                .invoke(editor, offset, offset + 1);
    }

    static void typeControllerInput(Node editor, javafx.scene.robot.Robot robot, KeyCode key, String expected)
            throws Exception {
        fx(() -> {
            assertSame(editor, editor.getScene().getFocusOwner());
            robot.keyType(key);
            return null;
        });
        await(() -> fx(() -> editorText(editor).equals(expected)));
    }

    static void scrollCodeFont(Node editor, double deltaY) {
        editor.fireEvent(new ScrollEvent(ScrollEvent.SCROLL, 0, 0, 0, 0,
                false, true, false, false, false, false, 0, deltaY, 0, deltaY,
                ScrollEvent.HorizontalTextScrollUnits.NONE, 0, ScrollEvent.VerticalTextScrollUnits.NONE, 0, 0, null));
    }

    static TabPane openDocumentTabs(Stage stage) {
        return (TabPane) stage.getScene().lookup("#code-document-tabs");
    }

    static Node activeDocumentEditor(Stage stage) {
        var selected = openDocumentTabs(stage).getSelectionModel().getSelectedItem();
        return selected.getContent().lookup(".code-editor");
    }

    static boolean activeDocumentIs(Stage stage, String name, String access) {
        var tabs = openDocumentTabs(stage);
        var selected = tabs == null ? null : tabs.getSelectionModel().getSelectedItem();
        return selected != null && selected.getText().equals(name) && selected.getTooltip().getText().contains(access);
    }

    static boolean activeDocumentReady(Stage stage, String name, String access) {
        return activeDocumentIs(stage, name, access) && visibleInWindow(activeDocumentEditor(stage));
    }

    static String documentLocation(Stage stage) {
        var tabs = openDocumentTabs(stage);
        var selected = tabs == null ? null : tabs.getSelectionModel().getSelectedItem();
        if (selected == null) {
            return "";
        }
        var context = selected.getTooltip().getText();
        assertEquals(context, tabs.getAccessibleHelp());
        int status = context.indexOf(" · ");
        return status < 0 ? context : context.substring(0, status);
    }

    static boolean documentNoticeContains(Stage stage, String reason) {
        var scene = stage.getScene();
        var notice = scene.lookup("#code-documents-notice");
        if (notice != null) {
            return notice.getAccessibleText() != null && notice.getAccessibleText().contains(reason);
        }
        var status = (Label) scene.lookup("#code-document-access");
        return status != null && status.getText().contains(reason);
    }

    static Object editorCall(Node editor, String method) throws Exception {
        return editor.getClass().getMethod(method).invoke(editor);
    }

    static void selectEditorRange(Node editor, int anchor, int caret) throws Exception {
        editor.getClass().getMethod("selectRange", int.class, int.class).invoke(editor, anchor, caret);
    }

    static void replaceEditorText(Node editor, int start, int end, String text) throws Exception {
        editor.getClass().getMethod("replaceText", int.class, int.class, String.class).invoke(editor, start, end, text);
    }

    static String editorText(Node editor) throws Exception {
        return (String) editorCall(editor, "getText");
    }

    static void closeActiveDocument(Stage stage) {
        chooseDocumentMenuItem(stage, "code-close-tab");
    }

    static void chooseDocumentMenuItem(Stage stage, String id) {
        chooseDocumentMenuItem(stage, openDocumentTabs(stage).getSelectionModel().getSelectedItem(), id);
    }

    static void chooseDocumentMenuItem(Stage stage, Tab target, String id) {
        var tabs = openDocumentTabs(stage);
        var menu = target.getContextMenu();
        menu.show(tabs, javafx.geometry.Side.TOP, 0, 0);
        assertTrue(menu.isShowing());
        var action = menu.getItems().stream().filter(item -> id.equals(item.getId()))
                .findFirst().orElseThrow();
        assertFalse(action.isDisable(), id);
        menu.hide();
        action.fire();
    }

    static Label codeFooter(javafx.scene.Scene scene) {
        return (Label) scene.lookup("#studio-footer");
    }

    static Tab tabWithId(TabPane tabs, String id) {
        return tabs.getTabs().stream().filter(tab -> id.equals(tab.getId())).findFirst().orElseThrow();
    }
}
