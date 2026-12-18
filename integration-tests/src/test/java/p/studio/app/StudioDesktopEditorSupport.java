package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.*;
import javafx.scene.robot.Robot;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import p.studio.api.ai.*;
import p.studio.api.automation.*;
import p.studio.api.execution.*;
import p.studio.api.preferences.*;
import p.studio.api.project.*;
import p.studio.api.session.*;
import p.studio.core.project.*;
import p.studio.ui.javafx.appearance.*;
import p.studio.ui.javafx.window.*;

class StudioDesktopEditorSupport {
    static List<String> codeStylesAt(Node editor, int offset) throws Exception {
        var styles =
                (Collection<?>)
                        editor.getClass()
                                .getMethod("getStyleOfChar", int.class)
                                .invoke(editor, offset);
        return styles.stream().map(String.class::cast).toList();
    }

    static double editorScrollY(Node editor) throws Exception {
        return (Double) editorCall(editor, "getEstimatedScrollY");
    }

    static Node openAuthoringDocument(Stage stage, TreeView<?> files, String name)
            throws Exception {
        openDocumentLeaf(files, name);
        await(() ->
                fx(() ->
                        openDocumentTabs(stage) != null
                                && openDocumentTabs(stage)
                                        .getSelectionModel()
                                        .getSelectedItem()
                                        .getText()
                                        .equals(name)));
        return fx(() -> activeDocumentEditor(stage));
    }

    static Tab documentTab(Stage stage, String name) {
        return openDocumentTabs(stage).getTabs().stream()
                .filter(tab -> name.equals(tab.getText()))
                .findFirst()
                .orElseThrow();
    }

    static List<String> documentTabNames(Stage stage) {
        return openDocumentTabs(stage).getTabs().stream().map(Tab::getText).toList();
    }

    static void beginDraftSave(Stage stage, String command) {
        Platform.runLater(() -> ((Button) stage.getScene().lookup("#" + command)).fire());
    }

    static Stage draftDestinationDialog() {
        return Window.getWindows().stream()
                .filter(window ->
                        window.isShowing()
                                && window.getScene() != null
                                && window.getScene().lookup("#code-document-save-as-dialog")
                                        != null)
                .map(Stage.class::cast)
                .findFirst()
                .orElse(null);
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
        return fx(() ->
                h.stage.getScene().lookup("#code-document-recovery-status") instanceof Label status
                        && status.getAccessibleText().equals("Recovery checkpoint confirmed"));
    }

    static void pressEditorEnter(Node editor) {
        editor.fireEvent(
                new KeyEvent(
                        KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
    }

    static Label authoringLineNumber(Node editor, int line) {
        return editor.lookupAll(".lineno").stream()
                .filter(Label.class::isInstance)
                .map(Label.class::cast)
                .filter(number -> number.getText().strip().equals(Integer.toString(line)))
                .findFirst()
                .orElse(null);
    }

    static void answerDocumentClose(String choice) throws Exception {
        await(() -> fx(() -> documentCloseDialog() != null));
        var dialog = fx(StudioDesktopEditorSupport::documentCloseDialog);
        fire(dialog, "code-document-close-" + choice);
    }

    static Stage documentCloseDialog() {
        return Window.getWindows().stream()
                .filter(window ->
                        window.isShowing()
                                && window.getScene() != null
                                && window.getScene().lookup("#code-document-close-dialog") != null)
                .map(Stage.class::cast)
                .findFirst()
                .orElse(null);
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
        return (Optional<Bounds>)
                editor.getClass()
                        .getMethod("getCharacterBoundsOnScreen", int.class, int.class)
                        .invoke(editor, offset, offset + 1);
    }

    static void typeControllerInput(Node editor, Robot robot, KeyCode key, String expected)
            throws Exception {
        fx(() -> {
            assertSame(editor, editor.getScene().getFocusOwner());
            robot.keyType(key);
            return null;
        });
        await(() -> fx(() -> editorText(editor).equals(expected)));
    }

    static void scrollCodeFont(Node editor, double deltaY) {
        editor.fireEvent(
                new ScrollEvent(
                        ScrollEvent.SCROLL,
                        0,
                        0,
                        0,
                        0,
                        false,
                        true,
                        false,
                        false,
                        false,
                        false,
                        0,
                        deltaY,
                        0,
                        deltaY,
                        ScrollEvent.HorizontalTextScrollUnits.NONE,
                        0,
                        ScrollEvent.VerticalTextScrollUnits.NONE,
                        0,
                        0,
                        null));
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
        return selected != null
                && selected.getText().equals(name)
                && selected.getTooltip().getText().contains(access);
    }

    static boolean activeDocumentReady(Stage stage, String name, String access) {
        return activeDocumentIs(stage, name, access)
                && visibleInWindow(activeDocumentEditor(stage));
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
            return notice.getAccessibleText() != null
                    && notice.getAccessibleText().contains(reason);
        }
        var status = (Label) scene.lookup("#code-document-access");
        return status != null && status.getText().contains(reason);
    }

    static Object editorCall(Node editor, String method) throws Exception {
        return editor.getClass().getMethod(method).invoke(editor);
    }

    static void selectEditorRange(Node editor, int anchor, int caret) throws Exception {
        editor.getClass()
                .getMethod("selectRange", int.class, int.class)
                .invoke(editor, anchor, caret);
    }

    static void replaceEditorText(Node editor, int start, int end, String text) throws Exception {
        editor.getClass()
                .getMethod("replaceText", int.class, int.class, String.class)
                .invoke(editor, start, end, text);
    }

    static String editorText(Node editor) throws Exception {
        return (String) editorCall(editor, "getText");
    }

    static void closeActiveDocument(Stage stage) {
        chooseDocumentMenuItem(stage, "code-close-tab");
    }

    static void chooseDocumentMenuItem(Stage stage, String id) {
        chooseDocumentMenuItem(
                stage, openDocumentTabs(stage).getSelectionModel().getSelectedItem(), id);
    }

    static void chooseDocumentMenuItem(Stage stage, Tab target, String id) {
        var tabs = openDocumentTabs(stage);
        var menu = target.getContextMenu();
        menu.show(tabs, Side.TOP, 0, 0);
        assertTrue(menu.isShowing());
        var action =
                menu.getItems().stream()
                        .filter(item -> id.equals(item.getId()))
                        .findFirst()
                        .orElseThrow();
        assertFalse(action.isDisable(), id);
        menu.hide();
        action.fire();
    }

    static Label codeFooter(Scene scene) {
        return (Label) scene.lookup("#studio-footer");
    }

    static Tab tabWithId(TabPane tabs, String id) {
        return tabs.getTabs().stream()
                .filter(tab -> id.equals(tab.getId()))
                .findFirst()
                .orElseThrow();
    }
}
