package p.studio.app;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;

import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.paint.Color;
import javafx.scene.robot.Robot;
import javafx.scene.shape.Shape;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import p.studio.ui.javafx.appearance.EditorTypeface;

final class StudioEditorAppearanceSupport {

    static void captureNaturalScene(Stage stage, String name) throws Exception {
        Thread.sleep(120);
        fx(() -> {
            var scene = stage.getScene();
            var screen = scene.getRoot().localToScreen(0, 0);
            var image =
                    new Robot()
                            .getScreenCapture(
                                    null,
                                    screen.getX(),
                                    screen.getY(),
                                    scene.getWidth(),
                                    scene.getHeight(),
                                    true);
            writeCapture(stage, name, image);
            return null;
        });
    }

    static boolean semanticCurrent(Node editor) {
        return editor != null
                && editor.getPseudoClassStates()
                        .contains(PseudoClass.getPseudoClass("semantic-current"));
    }

    static boolean hasSemanticText(Node editor) {
        return semanticCurrent(editor)
                && editor.lookupAll(".paragraph-text .text").stream()
                        .filter(Text.class::isInstance)
                        .anyMatch(node ->
                                node.getStyleClass().stream()
                                        .anyMatch(style -> style.startsWith("code-token-")));
    }

    static boolean hasTokenPaint(Node editor, String content, String color) {
        var expected = Color.web(color);
        return editor.lookupAll(".paragraph-text .text").stream()
                .anyMatch(node ->
                        node instanceof Text token
                                && token.getText().equals(content)
                                && expected.equals(token.getFill()));
    }

    static void assertTokenPaint(Node editor, String content, String color) {
        var expected = Color.web(color);
        var text =
                editor.lookupAll(".paragraph-text .text").stream()
                        .filter(Text.class::isInstance)
                        .map(Text.class::cast)
                        .filter(token -> token.getText().equals(content))
                        .toList();
        assertFalse(text.isEmpty(), "Rendered token: " + content);
        assertTrue(
                text.stream().allMatch(token -> token.getFill().equals(expected)),
                () -> content + " actual colors " + text.stream().map(Text::getFill).toList());
    }

    static void showPaletteCaret(Node editor) throws Exception {
        var visibility = Class.forName("org.fxmisc.richtext.Caret$CaretVisibility");
        editor.getClass()
                .getMethod("setShowCaret", visibility)
                .invoke(editor, visibility.getField("ON").get(null));
        editor.requestFocus();
    }

    static void assertEditorPalette(
            Node editor, String foreground, String selection, String lineNumber) throws Exception {
        // A read-only caret can be hidden by default. Keep the actual node visible for evidence.
        showPaletteCaret(editor);
        var scene = editor.getScene();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        var caret = (Shape) editor.lookup(".caret");
        assertNotNull(caret, "Editor caret node");
        assertEquals(Color.web(foreground), caret.getStroke());
        var selected =
                editor.lookupAll(".selection").stream()
                        .filter(Shape.class::isInstance)
                        .map(Shape.class::cast)
                        .filter(shape -> !shape.getBoundsInLocal().isEmpty())
                        .findFirst()
                        .orElseThrow();
        assertEquals(Color.web(selection), selected.getFill());
        var gutter = (Label) editor.lookup(".lineno");
        var expectedNumber = Color.web(lineNumber);
        assertEquals(expectedNumber, gutter.getTextFill());
        assertFalse(gutter.getText().isBlank(), "Rendered line number");
        var glyph =
                gutter.lookupAll(".text").stream()
                        .filter(Text.class::isInstance)
                        .map(Text.class::cast)
                        .filter(text ->
                                text.getParent() == gutter
                                        && gutter.getText().equals(text.getText()))
                        .findFirst()
                        .orElseThrow(() ->
                                new AssertionError("Missing number glyph: " + gutter.getText()));
        assertEquals(expectedNumber, glyph.getFill(), "Paint used by the rendered line number");
    }

    static String renderedCodeFamily(Stage stage, Node editor) {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        var glyph =
                editor.lookupAll(".paragraph-text .text").stream()
                        .filter(Text.class::isInstance)
                        .map(Text.class::cast)
                        .findFirst()
                        .orElseThrow();
        var family = glyph.getFont().getFamily();
        assertEquals(family, ((Label) editor.lookup(".lineno")).getFont().getFamily());
        return family;
    }

    @SuppressWarnings("unchecked")
    static ComboBox<EditorTypeface> editorTypefaceControl(Stage preferences) {
        return (ComboBox<EditorTypeface>) preferences.getScene().lookup("#editor-typeface-select");
    }
}
