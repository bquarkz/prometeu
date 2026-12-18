package p.studio.ui.javafx.code;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.event.EventHandler;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeTreeExpansion<T> {
    private final TreeView<T> tree;
    private final Function<T, String> id;
    private final Consumer<List<String>> changed;
    private final Button expand;
    private final Button collapse;
    private final EventHandler<TreeItem.TreeModificationEvent<T>> expansionChanged =
            this::branchChanged;
    private TreeItem<T> mountedRoot;
    private List<TreeItem<T>> branches = List.of();
    private LinkedHashSet<String> preferred;
    private boolean filtering;
    private boolean applying;

    CodeTreeExpansion(
            AppearanceContext appearance,
            TreeView<T> tree,
            String controlPrefix,
            Function<T, String> id,
            List<String> initial,
            Consumer<List<String>> changed) {
        this.tree = tree;
        this.id = id;
        this.changed = changed;
        preferred = initial == null ? null : new LinkedHashSet<>(initial);
        expand = button(appearance, controlPrefix, "expand", CodeIcon.EXPAND_ALL, true);
        collapse = button(appearance, controlPrefix, "collapse", CodeIcon.COLLAPSE_ALL, false);
        updateAvailability();
        appearance.onClose(() -> {
            detach();
            branches = List.of();
            expand.setOnAction(null);
            collapse.setOnAction(null);
        });
    }

    HBox header(TextField filter) {
        filter.setMinWidth(0);
        HBox.setHgrow(filter, Priority.ALWAYS);
        final var controls = new HBox(filter, expand, collapse);
        controls.setAlignment(Pos.CENTER_LEFT);
        controls.getStyleClass().add("code-tree-controls");
        return controls;
    }

    boolean isExpanded(String id) {
        return preferred != null && preferred.contains(id);
    }

    void show(TreeItem<T> root, boolean filtering) {
        detach();
        this.filtering = filtering;
        final var current = new ArrayList<TreeItem<T>>();
        for (final var child : root.getChildren()) {
            collectBranches(child, current);
        }
        branches = List.copyOf(current);
        tree.setRoot(root);
        mountedRoot = root;
        root.addEventHandler(TreeItem.branchExpandedEvent(), expansionChanged);
        root.addEventHandler(TreeItem.branchCollapsedEvent(), expansionChanged);
        updateAvailability();
    }

    private Button button(
            AppearanceContext appearance,
            String prefix,
            String action,
            CodeIcon icon,
            boolean opened) {
        final var button = new Button();
        button.setId("code-" + prefix + "-" + action + "-all");
        button.getStyleClass().addAll("code-icon-button", "code-tree-expansion");
        button.setGraphic(icon.graphic(appearance));
        final var hint = new Tooltip();
        button.setTooltip(hint);
        appearance.observe(() -> {
            final var label = appearance.text("code.tree." + action + "All");
            button.setAccessibleText(label);
            hint.setText(appearance.text("code.tree." + action + "AllHint"));
        });
        button.setOnAction(event -> applyAll(opened));
        return button;
    }

    private void updateAvailability() {
        expand.setDisable(branches.isEmpty());
        collapse.setDisable(branches.isEmpty());
    }

    private void detach() {
        if (mountedRoot != null) {
            mountedRoot.removeEventHandler(TreeItem.branchExpandedEvent(), expansionChanged);
            mountedRoot.removeEventHandler(TreeItem.branchCollapsedEvent(), expansionChanged);
            mountedRoot = null;
        }
    }

    private static <T> void collectBranches(TreeItem<T> item, List<TreeItem<T>> result) {
        if (!item.isLeaf()) {
            result.add(item);
            for (final var child : item.getChildren()) {
                collectBranches(child, result);
            }
        }
    }

    private void branchChanged(TreeItem.TreeModificationEvent<T> event) {
        if (applying
                || filtering
                || event.getTreeItem() == tree.getRoot()
                || event.getTreeItem().isLeaf()) {
            return;
        }
        final var previous = preferred;
        final var next =
                previous == null ? new LinkedHashSet<String>() : new LinkedHashSet<>(previous);
        if (previous == null) {
            for (final var branch : branches) {
                if (branch.isExpanded()) {
                    next.add(id.apply(branch.getValue()));
                }
            }
        } else {
            final var branch = event.getTreeItem();
            final var key = id.apply(branch.getValue());
            if (branch.isExpanded()) {
                next.add(key);
            } else {
                next.remove(key);
            }
        }
        publish(next);
    }

    private void applyAll(boolean opened) {
        applying = true;
        try {
            for (final var branch : branches) {
                branch.setExpanded(opened);
            }
        } finally {
            applying = false;
        }
        if (!filtering) {
            final var next = new LinkedHashSet<String>();
            if (opened) {
                if (preferred != null) {
                    next.addAll(preferred);
                }
                for (final var branch : branches) {
                    next.add(id.apply(branch.getValue()));
                }
            }
            publish(next);
        }
    }

    private void publish(LinkedHashSet<String> next) {
        if (!next.equals(preferred)) {
            preferred = next;
            changed.accept(List.copyOf(next));
        }
    }
}
