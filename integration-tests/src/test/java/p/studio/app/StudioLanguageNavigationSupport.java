package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopTreeSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;
import static p.studio.app.StudioLanguageNavigationSupport.*;
import static p.studio.app.StudioSourcePumpSupport.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import javafx.geometry.Point2D;
import javafx.scene.Node;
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

final class StudioLanguageNavigationSupport {
    static Point2D movePointerTo(Robot robot, Node node) {
        var bounds = node.getBoundsInLocal();
        var point = node.localToScreen(bounds.getCenterX(), bounds.getCenterY());
        assertNotNull(point);
        robot.mouseMove(point);
        return point;
    }

    static Stage openSymbolPicker(Stage owner, String command) throws Exception {
        await(() -> fx(() -> !owner.getScene().lookup("#code-command-" + command).isDisabled()));
        fire(owner, "code-command-" + command);
        return chatDialog("code-symbol-picker");
    }

    static void enterSymbolQuery(Stage picker, String text) throws Exception {
        fx(() -> {
            ((TextField) picker.getScene().lookup("#code-symbol-query")).setText(text);
            return null;
        });
    }

    static void awaitSymbolResults(Stage picker) throws Exception {
        await(() ->
                fx(() -> {
                    var list = (ListView<?>) picker.getScene().lookup("#code-symbol-results");
                    if (!list.getItems().isEmpty()) return true;
                    String message = ((Label) list.getPlaceholder()).getText();
                    assertTrue(
                            message.contains("Looking up symbols"),
                            () -> "Expected symbols: " + message);
                    return false;
                }));
    }

    static void controlClickCharacter(Robot robot, Node editor, int offset) throws Exception {
        await(() ->
                fx(() ->
                        visibleInWindow(editor)
                                && !editor.isDisabled()
                                && definitionClickBounds(editor, offset).isPresent()));
        fx(() -> {
            var bounds = definitionClickBounds(editor, offset).orElseThrow();
            robot.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            nativeControlClick(robot);
            return null;
        });
    }

    static void nativeControlClick(Robot robot) {
        robot.keyPress(KeyCode.CONTROL);
        try {
            robot.mouseClick(MouseButton.PRIMARY);
        } finally {
            robot.keyRelease(KeyCode.CONTROL);
        }
    }

    static void awaitDefinitionNotice(Stage stage) throws Exception {
        await(() ->
                fx(() ->
                        ((Label) stage.getScene().lookup("#code-document-access")).getTooltip()
                                != null));
    }

    static ContextMenu definitionChooser() {
        return navigationChooser("code-definition-targets");
    }

    static ContextMenu usageChooser() {
        return navigationChooser("code-usage-targets");
    }

    static ContextMenu navigationChooser(String id) {
        return Window.getWindows().stream()
                .filter(Window::isShowing)
                .filter(ContextMenu.class::isInstance)
                .map(ContextMenu.class::cast)
                .filter(menu -> id.equals(menu.getId()))
                .findFirst()
                .orElse(null);
    }

    static List<MenuItem> usageRows(ContextMenu chooser) {
        return chooser.getItems().stream()
                .filter(row -> !row.isDisable() && !(row instanceof SeparatorMenuItem))
                .toList();
    }

    static ProjectLanguageService.DefinitionResult projectDefinition(
            Path target,
            String text,
            int startLine,
            int startCharacter,
            int endLine,
            int endCharacter)
            throws Exception {
        var path = "src/" + target.getFileName();
        var location =
                new ProjectLanguageService.DefinitionTarget(
                        "local:" + target.toRealPath(),
                        path,
                        new ProjectSourceReader.SolutionSource(target.toRealPath().toString()),
                        text,
                        new ProjectLanguageService.Position(startLine, startCharacter),
                        new ProjectLanguageService.Position(endLine, endCharacter));
        return new ProjectLanguageService.DefinitionResult(
                ProjectLanguageService.DefinitionStatus.FOUND, List.of(location));
    }

    static void assertUnchangedDefinitionAttempt(Stage stage, Node origin, int tabs)
            throws Exception {
        fx(() -> {
            assertSame(origin, activeDocumentEditor(stage));
            assertEquals(6, editorCall(origin, "getAnchor"));
            assertEquals(3, editorCall(origin, "getCaretPosition"));
            assertEquals(tabs, openDocumentTabs(stage).getTabs().size());
            assertTrue(((ButtonBase) stage.getScene().lookup("#code-command-back")).isDisabled());
            return null;
        });
    }

    @SuppressWarnings("unchecked")
    static ComboBox<Double> textSizeControl(Stage preferences) {
        return (ComboBox<Double>) preferences.getScene().lookup("#scale-select");
    }

    static void selectLayoutFixtureScale(Stage preferences, double scale) {
        var control = textSizeControl(preferences);
        // Keep exercising legacy layout sizes that are supported but no longer offered as new
        // presets.
        if (!control.getItems().contains(scale)) {
            control.getItems().add(scale);
        }
        control.getSelectionModel().select(Double.valueOf(scale));
    }

    static void doubleClickSource(TreeCell<?> cell) {
        cell.fireEvent(
                new MouseEvent(
                        MouseEvent.MOUSE_CLICKED,
                        1,
                        1,
                        1,
                        1,
                        MouseButton.PRIMARY,
                        2,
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
                        null));
    }
}
