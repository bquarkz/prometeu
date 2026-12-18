package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;

import java.nio.charset.StandardCharsets;
import javafx.event.Event;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import javafx.stage.Window;

final class StudioLanguagePresentationSupport {
    static boolean codeProblemsCount(Stage stage, int count) {
        return ("Problems: " + count)
                .equals(stage.getScene().lookup("#code-show-problems").getAccessibleText());
    }

    static Label diagnosticsLabel(Stage stage) {
        return (Label)
                ((ListView<?>) stage.getScene().lookup("#code-problems-list")).getPlaceholder();
    }

    static void sendLanguageHover(Node editor, int offset) throws Exception {
        var point = editor.localToScreen(40, 35);
        var type = Class.forName("org.fxmisc.richtext.event.MouseOverTextEvent");
        editor.fireEvent(
                (Event)
                        type.getMethod("beginAt", Point2D.class, int.class)
                                .invoke(null, point, offset));
    }

    static boolean hasLanguageHover(Stage stage, String expected) {
        return Window.getWindows().stream()
                .filter(Tooltip.class::isInstance)
                .map(Tooltip.class::cast)
                .anyMatch(tip ->
                        "code-language-hover".equals(tip.getId())
                                && tip.isShowing()
                                && tip.getOwnerWindow() == stage
                                && tip.getText().contains(expected));
    }

    static String installedResource(String path) throws Exception {
        try (var stream =
                StudioLanguagePresentationSupport.class.getResourceAsStream(
                        "/game/stdlib/1/" + path)) {
            assertNotNull(stream, path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static void assertEditorResistsPaste(Node editor, String expected) throws Exception {
        assertFalse((Boolean) editorCall(editor, "isEditable"));
        var clipboard = Clipboard.getSystemClipboard();
        var prior = new ClipboardContent();
        clipboard.getContentTypes().forEach(type -> prior.put(type, clipboard.getContent(type)));
        try {
            var content = new ClipboardContent();
            content.putString("inserted text");
            assertTrue(clipboard.setContent(content));
            editor.fireEvent(
                    new KeyEvent(
                            KeyEvent.KEY_TYPED,
                            "!",
                            "!",
                            KeyCode.UNDEFINED,
                            false,
                            false,
                            false,
                            false));
            editor.fireEvent(
                    new KeyEvent(
                            KeyEvent.KEY_PRESSED, "", "", KeyCode.V, false, true, false, false));
            editor.fireEvent(
                    new KeyEvent(
                            KeyEvent.KEY_PRESSED, "", "", KeyCode.V, false, false, false, true));
            assertEquals(expected, editorText(editor));
        } finally {
            clipboard.setContent(prior);
        }
    }
}
