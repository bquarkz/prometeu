package p.studio.ui.javafx.code;

import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import javafx.geometry.Orientation;
import javafx.scene.Node;

/** Two independently mounted panes that keep their preferred divider when either pane is hidden. */
final class CodeDockPair extends CodeSplit {
    private final Node first;
    private final Node second;

    CodeDockPair(
            String id,
            Orientation orientation,
            Node first,
            Node second,
            DoubleSupplier preferred,
            DoubleConsumer commit) {
        super(id, orientation);
        this.first = first;
        this.second = second;
        trackDividers(
                () -> new double[] {preferred.getAsDouble()},
                index -> commit.accept(getDividerPositions()[index]));
    }

    void show(boolean showFirst, boolean showSecond) {
        if (getItems().contains(first) == showFirst && getItems().contains(second) == showSecond) {
            return;
        }
        setShown(first, showFirst, 0);
        setShown(second, showSecond, getItems().size());
        restorePositions();
    }

    private void setShown(Node pane, boolean shown, int index) {
        if (shown) {
            if (!getItems().contains(pane)) {
                getItems().add(index, pane);
            }
        } else {
            getItems().remove(pane);
        }
    }
}
