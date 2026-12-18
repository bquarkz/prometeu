package p.studio.ui.javafx.shell;

import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;

/** Places identity beside selectors when space permits, or above them at narrow widths. */
final class PresentationToolbar extends Region {
    private final HBox identity;
    private final FlowPane selectors;
    private static final double GAP = 28, ROW_GAP = 16;

    PresentationToolbar(HBox identity, FlowPane selectors) {
        this.identity = identity;
        this.selectors = selectors;
        getChildren().addAll(identity, selectors);
        getStyleClass().add("studio-toolbar");
    }

    @Override
    public javafx.geometry.Orientation getContentBias() {
        return javafx.geometry.Orientation.HORIZONTAL;
    }

    @Override
    protected double computeMinWidth(double height) {
        return snappedLeftInset()
                + snappedRightInset()
                + Math.max(identity.minWidth(-1), selectors.minWidth(-1));
    }

    @Override
    protected double computePrefWidth(double height) {
        return snappedLeftInset()
                + snappedRightInset()
                + identity.prefWidth(-1)
                + GAP
                + selectors.prefWidth(-1);
    }

    @Override
    protected double computePrefHeight(double width) {
        double inner =
                width < 0
                        ? computePrefWidth(-1)
                        : Math.max(0, width - snappedLeftInset() - snappedRightInset());
        double idWidth = identity.prefWidth(-1), idHeight = identity.prefHeight(idWidth);
        boolean beside = inner >= idWidth + GAP + selectors.minWidth(-1);
        double selectorHeight = selectors.prefHeight(beside ? inner - idWidth - GAP : inner);
        return snappedTopInset()
                + snappedBottomInset()
                + (beside
                        ? Math.max(idHeight, selectorHeight)
                        : idHeight + ROW_GAP + selectorHeight);
    }

    @Override
    protected void layoutChildren() {
        double x = snappedLeftInset(), y = snappedTopInset();
        double inner = Math.max(0, getWidth() - x - snappedRightInset());
        double idWidth = identity.prefWidth(-1), idHeight = identity.prefHeight(idWidth);
        boolean beside = inner >= idWidth + GAP + selectors.minWidth(-1);
        double selectorWidth = beside ? inner - idWidth - GAP : inner;
        double selectorHeight = selectors.prefHeight(selectorWidth);
        identity.resizeRelocate(
                x,
                y + (beside ? Math.max(0, (selectorHeight - idHeight) / 2) : 0),
                idWidth,
                idHeight);
        selectors.resizeRelocate(
                beside ? x + idWidth + GAP : x,
                beside ? y : y + idHeight + ROW_GAP,
                selectorWidth,
                selectorHeight);
    }
}
