package p.studio.ui.javafx.code;

import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.SplitPane;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;

/** Restores preferred ratios and reports only a completed drag of an owned divider. */
class CodeSplit extends SplitPane {
    private Supplier<double[]> preferredPositions = () -> new double[0];
    private IntConsumer dividerCommitted = index -> {};
    private List<Node> pressedItems = List.of();
    private SplitPane.Divider pressedDivider;
    private double positionAtPress;
    private boolean dragged;
    private double layoutLength = -1;

    CodeSplit(String id, Orientation orientation) {
        setId(id);
        setOrientation(orientation);
        setMinSize(0, 0);
        getStyleClass().addAll("studio-workspace-split", "code-dock-split");
        addEventFilter(MouseEvent.MOUSE_PRESSED, this::pressed);
        addEventFilter(
                MouseEvent.MOUSE_DRAGGED,
                event -> {
                    if (pressedDivider != null && event.isPrimaryButtonDown()) {
                        dragged = true;
                    }
                });
        addEventFilter(MouseEvent.MOUSE_RELEASED, this::released);
    }

    void trackDividers(Supplier<double[]> positions, IntConsumer commit) {
        preferredPositions = positions;
        dividerCommitted = commit;
        restorePositions();
    }

    void restorePositions() {
        var positions = preferredPositions.get();
        if (positions.length == getDividers().size()) {
            setDividerPositions(positions);
        }
    }

    @Override
    protected void layoutChildren() {
        var length = getOrientation() == Orientation.HORIZONTAL ? getWidth() : getHeight();
        if (length > 0 && length != layoutLength && pressedDivider == null) {
            layoutLength = length;
            restorePositions();
        }
        super.layoutChildren();
    }

    private void pressed(MouseEvent event) {
        if (event.getButton() != MouseButton.PRIMARY) {
            return;
        }
        pressedDivider = null;
        pressedItems = List.of();
        dragged = false;
        int index = dividerIndex(event.getTarget());
        if (index >= 0 && index < getDividers().size()) {
            pressedDivider = getDividers().get(index);
            pressedItems = List.copyOf(getItems());
            positionAtPress = pressedDivider.getPosition();
        }
    }

    private int dividerIndex(Object target) {
        Node node = target instanceof Node source ? source : null;
        while (node != null
                && !(node instanceof SplitPane)
                && !node.getStyleClass().contains("split-pane-divider")) {
            node = node.getParent();
        }
        if (node == null || node.getParent() != this) {
            return -1;
        }
        return getChildrenUnmodifiable().stream()
                .filter(child -> child.getStyleClass().contains("split-pane-divider"))
                .toList()
                .indexOf(node);
    }

    private void released(MouseEvent event) {
        if (event.getButton() != MouseButton.PRIMARY || pressedDivider == null) {
            return;
        }
        int index = getDividers().indexOf(pressedDivider);
        double position = pressedDivider.getPosition();
        boolean moved =
                dragged
                        && index >= 0
                        && getItems().equals(pressedItems)
                        && getWidth() > 0
                        && getHeight() > 0
                        && position > 0
                        && position < 1
                        && Math.abs(position - positionAtPress) > 1e-6;
        pressedDivider = null;
        pressedItems = List.of();
        dragged = false;
        if (moved) {
            dividerCommitted.accept(index);
        }
    }
}
