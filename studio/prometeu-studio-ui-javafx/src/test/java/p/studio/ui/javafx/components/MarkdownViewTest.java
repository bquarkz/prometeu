package p.studio.ui.javafx.components;

import static org.junit.jupiter.api.Assertions.*;

import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import org.junit.jupiter.api.Test;

class MarkdownViewTest {
    @Test
    void headingsResolveUnicodePercentEncodingAndDuplicates() {
        var view =
                MarkdownView.createInteractive(
                        "# Olá mundo\n\n# Ola\u0301 mundo\n\n# Olá mundo-1\n",
                        destination -> fail(destination));
        assertTrue(view.anchor("ol%C3%A1-mundo").isPresent());
        assertTrue(view.anchor("ola\u0301-mundo-1").isPresent());
        assertTrue(view.anchor("olá-mundo-1-1").isPresent());
        assertTrue(view.anchor("%XX").isEmpty());
        assertTrue(view.anchor("missing").isEmpty());
    }

    @Test
    void rendersDocumentationAsStyledNativeText() {
        var view =
                MarkdownView.create(
                        """
                        # Draw

                        **Draws** a `pixel`.

                        - First point
                        - Second point

                        ```pbs
                        draw_pixel(x, y);
                        ```
                        """);
        assertEquals(2, view.getChildren().size());
        var prose = (TextFlow) view.getChildren().get(0);
        var texts = prose.getChildren().stream().map(Text.class::cast).toList();
        var rendered = texts.stream().map(Text::getText).reduce("", String::concat);
        assertTrue(rendered.contains("Draws a pixel."));
        assertTrue(rendered.contains("• First point"));
        assertFalse(rendered.contains("**"));
        assertTrue(
                texts.stream()
                        .anyMatch(t ->
                                t.getText().equals("Draws")
                                        && t.getStyleClass().contains("conversation-bold")));
        assertTrue(
                texts.stream()
                        .anyMatch(t ->
                                t.getText().equals("pixel")
                                        && t.getStyleClass().contains("conversation-inline-code")));
        var code = (TextFlow) view.getChildren().get(1);
        assertTrue(code.getStyleClass().contains("markdown-code-block"));
        assertEquals("draw_pixel(x, y);\n", ((Text) code.getChildren().get(0)).getText());
    }
}
