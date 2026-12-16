package p.studio.ui.javafx.code;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.text.TextFlow;

/** Keeps the line number and the reserved indicator lane attached to the native paragraph. */
final class CodeGutter extends HBox {
    private final StackPane indicatorLane = new StackPane();
    private final StackPane breakpointLane = new StackPane();

    CodeGutter(Node number, Node fold, Node breakpoint) {
        indicatorLane.getStyleClass().add("code-editor-indicator-lane");
        breakpointLane.getStyleClass().add("code-editor-breakpoint-lane");
        breakpointLane.setMaxHeight(Double.MAX_VALUE);
        setFold(fold);
        setBreakpoint(breakpoint);
        getStyleClass().add("code-editor-gutter");
        setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(number, breakpointLane, indicatorLane);
    }

    void setBreakpoint(Node breakpoint) {
        breakpointLane.getChildren().clear();
        if (breakpoint != null) breakpointLane.getChildren().add(breakpoint);
    }

    void setFold(Node fold) {
        indicatorLane.getChildren().clear();
        if (fold != null) indicatorLane.getChildren().add(fold);
        indicatorLane.setMouseTransparent(fold == null);
    }

    TextFlow paragraphText() {
        // RichTextFX puts the graphic beside the rendered TextFlow in the paragraph cell.
        var paragraph = getParent();
        if (paragraph != null) {
            for (var child : paragraph.getChildrenUnmodifiable()) {
                if (child instanceof TextFlow text) {
                    return text;
                }
            }
        }
        return null;
    }
}
