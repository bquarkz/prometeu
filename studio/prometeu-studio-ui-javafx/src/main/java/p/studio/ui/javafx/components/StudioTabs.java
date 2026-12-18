package p.studio.ui.javafx.components;

import java.util.ArrayList;
import java.util.List;
import javafx.css.PseudoClass;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.layout.Region;
import javafx.scene.shape.*;

/** Native tabs with stepped upper corners and a flat base joined to the content surface. */
public final class StudioTabs extends TabPane {
    private static final Object OUTLINE = new Object();
    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");
    private final Path contentOutline = new Path();

    public StudioTabs(Tab... tabs) {
        super(tabs);
        if (getTabs().stream().anyMatch(NavigationGuard.class::isInstance))
            setSelectionModel(new GuardedSelection(getSelectionModel()));
        getStyleClass().add("studio-tabs");
        contentOutline.setId("tab-content-outline");
        contentOutline.getStyleClass().add("studio-tab-content-outline");
        contentOutline.setManaged(false);
        contentOutline.setMouseTransparent(true);
        contentOutline.setFill(null);
        contentOutline.setViewOrder(-1);
    }

    /** A project workspace may finish an edit before the requested tab becomes active. */
    public interface NavigationGuard {
        void beforeLeaving(Runnable navigate);
    }

    private final class GuardedSelection extends SingleSelectionModel<Tab> {
        private final SingleSelectionModel<Tab> nativeModel;

        GuardedSelection(SingleSelectionModel<Tab> model) {
            nativeModel = model;
            setSelectedIndex(model.getSelectedIndex());
            setSelectedItem(model.getSelectedItem());
            model.selectedIndexProperty()
                    .addListener((o, old, index) -> setSelectedIndex(index.intValue()));
            model.selectedItemProperty().addListener((o, old, tab) -> setSelectedItem(tab));
        }

        @Override
        protected int getItemCount() {
            return getTabs().size();
        }

        @Override
        protected Tab getModelItem(int index) {
            return getTabs().get(index);
        }

        @Override
        public void select(int index) {
            if (index >= 0 && index < getItemCount()) select(getModelItem(index));
        }

        @Override
        public void select(Tab target) {
            Tab source = getSelectedItem();
            if (target == null || !getTabs().contains(target)) return;
            if (source != target && source instanceof NavigationGuard guard) {
                guard.beforeLeaving(() -> {
                    if (getSelectedItem() == source && getTabs().contains(target))
                        nativeModel.select(target);
                });
            } else nativeModel.select(target);
        }

        @Override
        public void clearSelection() {
            if (getSelectedItem() instanceof NavigationGuard guard)
                guard.beforeLeaving(nativeModel::clearSelection);
            else nativeModel.clearSelection();
        }
    }

    @Override
    protected double computeMinHeight(double width) {
        double header = 0;
        var area = styledChild(this, "tab-header-area");
        if (area instanceof Region region) header = region.prefHeight(width);
        var selected = getSelectionModel().getSelectedItem();
        double content = 0;
        if (selected != null && selected.getContent() instanceof Region region) {
            content = region.minHeight(width);
            if (region.getParent() instanceof Region contentArea) {
                content = Math.max(content, contentArea.minHeight(width));
            }
        }
        return Math.max(
                super.computeMinHeight(width),
                snappedTopInset() + snappedBottomInset() + header + content);
    }

    @Override
    protected void layoutChildren() {
        var headers = ownHeaders();
        uniformTabWidths(headers);
        super.layoutChildren();
        for (var header : headers) {
            if (header.getProperties().putIfAbsent(OUTLINE, Boolean.TRUE) == null) {
                PixelGeometry.applyTab(header);
            }
        }
        if (!getChildren().contains(contentOutline)) getChildren().add(contentOutline);
        layoutContentOutline(headers);
    }

    private List<Region> ownHeaders() {
        var headerArea = styledChild(this, "tab-header-area");
        var region = styledChild(headerArea, "headers-region");
        if (region == null) {
            return List.of();
        }
        return region.getChildrenUnmodifiable().stream()
                .filter(node -> node.getStyleClass().contains("tab"))
                .filter(Region.class::isInstance)
                .map(Region.class::cast)
                .toList();
    }

    private static Parent styledChild(Parent parent, String styleClass) {
        if (parent == null) {
            return null;
        }
        return parent.getChildrenUnmodifiable().stream()
                .filter(node -> node.getStyleClass().contains(styleClass))
                .filter(Parent.class::isInstance)
                .map(Parent.class::cast)
                .findFirst()
                .orElse(null);
    }

    private void uniformTabWidths(List<Region> headers) {
        double width = 0;
        for (var header : headers)
            if (header.lookup(".tab-label") instanceof Label label) {
                double natural = label.prefWidth(-1);
                var close = header.lookup(".tab-close-button");
                if (close instanceof Region button && button.isManaged())
                    natural += button.prefWidth(-1);
                width =
                        Math.max(
                                width,
                                natural
                                        + header.getInsets().getLeft()
                                        + header.getInsets().getRight());
            }
        if (width > 0) {
            width = Math.ceil(width);
            if (getTabMinWidth() != width) setTabMinWidth(width);
            if (getTabMaxWidth() != width) setTabMaxWidth(width);
        }
    }

    private void layoutContentOutline(List<Region> headers) {
        var selected = getSelectionModel().getSelectedItem();
        var content = selected == null ? null : selected.getContent();
        var area = content == null ? null : content.getParent();
        if (area == null || !area.isVisible()) {
            contentOutline.setVisible(false);
            return;
        }
        var bounds = sceneToLocal(area.localToScene(area.getLayoutBounds()));
        if (bounds.getWidth() <= 2 || bounds.getHeight() <= 2) {
            contentOutline.setVisible(false);
            return;
        }
        double left = bounds.getMinX() + 1,
                right = bounds.getMaxX() - 1,
                top = bounds.getMinY() + 1,
                bottom = bounds.getMaxY() - 1;
        var edges = new ArrayList<PathElement>();
        edges.add(new MoveTo(left, top));
        edges.add(new LineTo(left, bottom));
        edges.add(new LineTo(right, bottom));
        edges.add(new LineTo(right, top));
        var header =
                headers.stream()
                        .filter(tab -> tab.getPseudoClassStates().contains(SELECTED))
                        .findFirst()
                        .orElse(null);
        if (header == null) {
            edges.add(new LineTo(left, top));
        } else {
            var tab = sceneToLocal(header.localToScene(header.getLayoutBounds()));
            double openingLeft = Math.max(left, Math.min(right, tab.getMinX() + 1));
            double openingRight = Math.max(openingLeft, Math.min(right, tab.getMaxX() - 1));
            double join = Math.min(top, tab.getMaxY() - 1);
            edges.add(new LineTo(openingRight, top));
            edges.add(new LineTo(openingRight, join));
            edges.add(new MoveTo(left, top));
            edges.add(new LineTo(openingLeft, top));
            edges.add(new LineTo(openingLeft, join));
        }
        contentOutline.getElements().setAll(edges);
        contentOutline.setOpacity(selected.isDisable() ? .45 : 1);
        contentOutline.setVisible(true);
    }
}
