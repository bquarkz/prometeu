package p.studio.ui.javafx.components;

import javafx.beans.binding.Bindings;
import javafx.beans.binding.DoubleExpression;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;
import javafx.scene.text.*;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.StyleClassedTextArea;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Selectable native text, sized to its content. Code owns its horizontal scroll. */
final class ConversationText extends VirtualizedScrollPane<StyleClassedTextArea> {
    private final StyleClassedTextArea area;

    ConversationText(
            ConversationMarkdown.Section section,
            boolean streaming,
            AppearanceContext context,
            DoubleExpression availableWidth) {
        super(
                new StyleClassedTextArea(),
                section.code()
                        ? ScrollPane.ScrollBarPolicy.AS_NEEDED
                        : ScrollPane.ScrollBarPolicy.NEVER,
                ScrollPane.ScrollBarPolicy.NEVER);
        area = getContent();
        area.setEditable(false);
        area.setWrapText(!section.code());
        area.getStyleClass()
                .addAll(
                        "conversation-text",
                        section.code() ? "conversation-code" : "conversation-prose");
        area.replaceText(section.text());
        for (var span : section.spans())
            if (span.start() < area.getLength())
                area.setStyle(span.start(), Math.min(span.end(), area.getLength()), span.styles());
        area.setFocusTraversable(!streaming);
        if (streaming) {
            area.addEventFilter(
                    MouseEvent.ANY,
                    event -> {
                        if (!event.getEventType().equals(MouseEvent.MOUSE_MOVED)) event.consume();
                    });
            area.addEventFilter(KeyEvent.ANY, KeyEvent::consume);
        }
        area.setShowCaret(org.fxmisc.richtext.Caret.CaretVisibility.OFF);
        setMinWidth(0);
        setMaxWidth(Double.MAX_VALUE);
        // Measure against the known bubble width, rather than nesting two virtual-flow
        // height estimates. Initial zero-width estimates otherwise leave huge blank cells.
        var paragraphs = new java.util.ArrayList<TextFlow>();
        int offset = 0, firstSpan = 0;
        for (String line : section.text().split("\n", -1)) {
            var measure = new TextFlow();
            int position = 0;
            while (firstSpan < section.spans().size()
                    && section.spans().get(firstSpan).end() <= offset) firstSpan++;
            for (int spanIndex = firstSpan; spanIndex < section.spans().size(); spanIndex++) {
                var span = section.spans().get(spanIndex);
                if (span.start() >= offset + line.length()) break;
                int start = Math.max(0, span.start() - offset),
                        end = Math.min(line.length(), span.end() - offset);
                if (start >= end) continue;
                if (start > position)
                    measure.getChildren()
                            .add(
                                    measureText(
                                            line.substring(position, start),
                                            java.util.List.of(),
                                            context));
                measure.getChildren()
                        .add(measureText(line.substring(start, end), span.styles(), context));
                position = end;
            }
            if (position < line.length())
                measure.getChildren()
                        .add(measureText(line.substring(position), java.util.List.of(), context));
            if (line.isEmpty())
                measure.getChildren().add(measureText(" ", java.util.List.of(), context));
            paragraphs.add(measure);
            offset += line.length() + 1;
        }
        prefHeightProperty()
                .bind(
                        Bindings.createDoubleBinding(
                                () ->
                                        Math.max(
                                                28.,
                                                paragraphs.stream()
                                                                .mapToDouble(paragraph ->
                                                                        Math.ceil(
                                                                                paragraph
                                                                                        .prefHeight(
                                                                                                section
                                                                                                                .code()
                                                                                                        ? Double
                                                                                                                .MAX_VALUE
                                                                                                        : Math
                                                                                                                .max(
                                                                                                                        40,
                                                                                                                        availableWidth
                                                                                                                                        .get()
                                                                                                                                - 8))))
                                                                .sum()
                                                        + (section.code() ? 28 : 8)),
                                availableWidth));
        minHeightProperty().bind(prefHeightProperty());
        maxHeightProperty().bind(prefHeightProperty());
        setAccessibleText(section.text());
    }

    private static Text measureText(
            String text, java.util.List<String> styles, AppearanceContext context) {
        double size = 16.5 * context.settings().scale();
        if (styles.contains("conversation-heading-1")) size *= 1.35;
        else if (styles.contains("conversation-heading-2")) size *= 1.2;
        else if (styles.contains("conversation-heading-3")) size *= 1.1;
        var node = new Text(text);
        node.setFont(
                Font.font(
                        context.family(context.settings().typeface()),
                        styles.contains("conversation-bold")
                                        || styles.stream()
                                                .anyMatch(s -> s.startsWith("conversation-heading"))
                                ? FontWeight.BOLD
                                : FontWeight.NORMAL,
                        styles.contains("conversation-italic")
                                ? FontPosture.ITALIC
                                : FontPosture.REGULAR,
                        size));
        return node;
    }

    void dispose() {
        prefHeightProperty().unbind();
        minHeightProperty().unbind();
        maxHeightProperty().unbind();
        area.dispose();
    }
}
