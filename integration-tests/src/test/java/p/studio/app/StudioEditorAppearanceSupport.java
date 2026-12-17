package p.studio.app;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import p.studio.ui.javafx.appearance.EditorTypeface;

import static org.junit.jupiter.api.Assertions.*;
import static p.studio.app.StudioDesktopEditorSupport.*;
import static p.studio.app.StudioDesktopUiSupport.*;
import static p.studio.app.StudioDesktopWindowSupport.*;

final class StudioEditorAppearanceSupport {
    static CompletableFuture<List<String>> firstTabStyles(Stage stage, String name, int offset)
            throws Exception {
        var styles = new CompletableFuture<List<String>>();
        fx(() -> {
            var tabs = openDocumentTabs(stage).getTabs();
            tabs.addListener(new javafx.collections.ListChangeListener<Tab>() {
                @Override public void onChanged(Change<? extends Tab> change) {
                    while (change.next()) {
                        for (var tab : change.getAddedSubList()) {
                            if (name.equals(tab.getText())) {
                                try {
                                    var editor = tab.getContent().lookup(".code-editor");
                                    styles.complete(codeStylesAt(editor, offset));
                                } catch (Exception failure) {
                                    styles.completeExceptionally(failure);
                                }
                                tabs.removeListener(this);
                                return;
                            }
                        }
                    }
                }
            });
            return null;
        });
        return styles;
    }

    static void captureNaturalScene(Stage stage, String name) throws Exception {
        Thread.sleep(120);
        fx(() -> {
            var scene = stage.getScene();
            var screen = scene.getRoot().localToScreen(0, 0);
            var image = new javafx.scene.robot.Robot().getScreenCapture(null, screen.getX(), screen.getY(),
                    scene.getWidth(), scene.getHeight(), true);
            writeCapture(stage, name, image);
            return null;
        });
    }

    static boolean semanticCurrent(Node editor) {
        return editor != null && editor.getPseudoClassStates()
                .contains(javafx.css.PseudoClass.getPseudoClass("semantic-current"));
    }

    static boolean hasSemanticText(Node editor) {
        return semanticCurrent(editor) && editor.lookupAll(".paragraph-text .text").stream()
                .filter(Text.class::isInstance).anyMatch(node -> node.getStyleClass().stream()
                        .anyMatch(style -> style.startsWith("code-token-")));
    }

    static boolean hasTokenPaint(Node editor, String content, String color) {
        var expected = javafx.scene.paint.Color.web(color);
        return editor.lookupAll(".paragraph-text .text").stream().anyMatch(node -> node instanceof Text token
                && token.getText().equals(content) && expected.equals(token.getFill()));
    }

    static void assertTokenPaint(Node editor, String content, String color) {
        var expected = javafx.scene.paint.Color.web(color);
        var text = editor.lookupAll(".paragraph-text .text").stream()
                .filter(Text.class::isInstance).map(Text.class::cast)
                .filter(token -> token.getText().equals(content)).toList();
        assertFalse(text.isEmpty(), "Rendered token: " + content);
        assertTrue(text.stream().allMatch(token -> token.getFill().equals(expected)),
                () -> content + " actual colors " + text.stream().map(Text::getFill).toList());
    }

    static void showPaletteCaret(Node editor) throws Exception {
        var visibility = Class.forName("org.fxmisc.richtext.Caret$CaretVisibility");
        editor.getClass().getMethod("setShowCaret", visibility).invoke(editor, visibility.getField("ON").get(null));
        editor.requestFocus();
    }

    static void assertEditorPalette(Node editor, String foreground, String selection, String lineNumber) throws Exception {
        // A read-only caret can be hidden by default. Keep the actual node visible for evidence.
        showPaletteCaret(editor);
        var scene = editor.getScene();
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        var caret = (javafx.scene.shape.Shape) editor.lookup(".caret");
        assertNotNull(caret, "Editor caret node");
        assertEquals(javafx.scene.paint.Color.web(foreground), caret.getStroke());
        var selected = editor.lookupAll(".selection").stream().filter(javafx.scene.shape.Shape.class::isInstance)
                .map(javafx.scene.shape.Shape.class::cast).filter(shape -> !shape.getBoundsInLocal().isEmpty())
                .findFirst().orElseThrow();
        assertEquals(javafx.scene.paint.Color.web(selection), selected.getFill());
        var gutter = (Label) editor.lookup(".lineno");
        var expectedNumber = javafx.scene.paint.Color.web(lineNumber);
        assertEquals(expectedNumber, gutter.getTextFill());
        assertFalse(gutter.getText().isBlank(), "Rendered line number");
        var glyph = gutter.lookupAll(".text").stream().filter(Text.class::isInstance)
                .map(Text.class::cast)
                .filter(text -> text.getParent() == gutter && gutter.getText().equals(text.getText()))
                .findFirst().orElseThrow(() -> new AssertionError("Missing number glyph: " + gutter.getText()));
        assertEquals(expectedNumber, glyph.getFill(), "Paint used by the rendered line number");
    }

    static Set<javafx.scene.paint.Paint> semanticPaints(Node editor) {
        if (!semanticCurrent(editor)) {
            return Set.of();
        }
        var result = new HashSet<javafx.scene.paint.Paint>();
        for (var node : editor.lookupAll(".paragraph-text .text")) {
            if (node instanceof Text text && node.getStyleClass().stream()
                    .anyMatch(style -> style.startsWith("code-token-"))) {
                result.add(text.getFill());
            }
        }
        return result;
    }

    static String renderedCodeFamily(Stage stage, Node editor) {
        stage.getScene().getRoot().applyCss();
        stage.getScene().getRoot().layout();
        var glyph = editor.lookupAll(".paragraph-text .text").stream().filter(Text.class::isInstance)
                .map(Text.class::cast).findFirst().orElseThrow();
        var family = glyph.getFont().getFamily();
        assertEquals(family, ((Label) editor.lookup(".lineno")).getFont().getFamily());
        return family;
    }

    @SuppressWarnings("unchecked")
    static ComboBox<EditorTypeface> editorTypefaceControl(Stage preferences) {
        return (ComboBox<EditorTypeface>) preferences.getScene().lookup("#editor-typeface-select");
    }
}
