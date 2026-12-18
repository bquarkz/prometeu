package p.studio.ui.javafx.components;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import javafx.scene.Node;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;

/** Native, non-interactive Markdown content for compact documentation surfaces. */
public final class MarkdownView {
    private MarkdownView() {}

    public static VBox create(String markdown) {
        var content = new VBox(6);
        content.getStyleClass().add("markdown-view");
        content.setMinWidth(440);
        content.setPrefWidth(440);
        content.setMaxWidth(440);
        content.setMaxHeight(Region.USE_PREF_SIZE);
        for (var section : ConversationMarkdown.parse(markdown)) {
            var flow = new TextFlow();
            flow.getStyleClass().add(section.code() ? "markdown-code-block" : "markdown-prose");
            int position = 0;
            for (var span : section.spans()) {
                int start = Math.min(span.start(), section.text().length());
                int end = Math.min(span.end(), section.text().length());
                if (start > position)
                    flow.getChildren().add(text(section.text().substring(position, start)));
                if (end > start) {
                    var text = text(section.text().substring(start, end));
                    text.getStyleClass().addAll(span.styles());
                    flow.getChildren().add(text);
                }
                position = Math.max(position, end);
            }
            if (position < section.text().length()) {
                flow.getChildren().add(text(section.text().substring(position)));
            }
            content.getChildren().add(flow);
        }
        return content;
    }

    /** Interactive, width-responsive documentation; the caller owns navigation and scrolling. */
    public record Interactive(VBox node, Map<String, Node> anchors) {
        public Optional<Node> anchor(String name) {
            if (name == null) return Optional.empty();
            try {
                // URLDecoder otherwise treats a literal plus as a form-encoded space.
                String decoded =
                        URLDecoder.decode(name.replace("+", "%2B"), StandardCharsets.UTF_8);
                return Optional.ofNullable(
                        anchors.get(Normalizer.normalize(decoded, Normalizer.Form.NFC)));
            } catch (IllegalArgumentException invalidEncoding) {
                return Optional.empty();
            }
        }
    }

    public static Interactive createInteractive(String markdown, Consumer<String> onLink) {
        Objects.requireNonNull(onLink, "onLink");
        var content = new VBox(6);
        content.getStyleClass().add("markdown-view");
        content.setMinWidth(0);
        content.setMaxWidth(Double.MAX_VALUE);
        var anchors = new LinkedHashMap<String, Node>();
        for (var section : ConversationMarkdown.parseInteractive(markdown)) {
            var flow = new TextFlow();
            flow.setMinWidth(0);
            flow.getStyleClass().add(section.code() ? "markdown-code-block" : "markdown-prose");
            if (section.anchor() != null) anchors.put(section.anchor(), flow);
            int position = 0;
            var spans = section.spans();
            for (int i = 0; i < spans.size(); i++) {
                var span = spans.get(i);
                int start = Math.min(span.start(), section.text().length());
                int end = Math.min(span.end(), section.text().length());
                if (start > position)
                    flow.getChildren().add(text(section.text().substring(position, start)));
                if (span.destination() != null) {
                    while (i + 1 < spans.size()
                            && spans.get(i + 1).start() == end
                            && span.destination().equals(spans.get(i + 1).destination())) {
                        end = Math.min(spans.get(++i).end(), section.text().length());
                    }
                    if (end > start) {
                        var link = new Hyperlink(section.text().substring(start, end));
                        link.getStyleClass().add("conversation-link");
                        link.setAccessibleText(link.getText());
                        link.setOnAction(event -> onLink.accept(span.destination()));
                        flow.getChildren().add(link);
                    }
                } else if (end > start) {
                    var styled = text(section.text().substring(start, end));
                    styled.getStyleClass().addAll(span.styles());
                    flow.getChildren().add(styled);
                }
                position = Math.max(position, end);
            }
            if (position < section.text().length())
                flow.getChildren().add(text(section.text().substring(position)));
            if (section.code()) {
                // The code keeps its natural width; only its own viewport scrolls horizontally.
                flow.setMinWidth(Region.USE_PREF_SIZE);
                var scroll = new ScrollPane(flow);
                scroll.getStyleClass().add("markdown-code-scroll");
                scroll.setFitToHeight(true);
                scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
                scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
                scroll.setMinWidth(0);
                scroll.setMaxWidth(Double.MAX_VALUE);
                content.getChildren().add(scroll);
            } else {
                content.getChildren().add(flow);
            }
        }
        return new Interactive(content, Map.copyOf(anchors));
    }

    private static Text text(String value) {
        var text = new Text(value);
        text.getStyleClass().add("markdown-text");
        return text;
    }
}
