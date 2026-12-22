package p.studio.ui.javafx.code;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import p.studio.api.session.ProjectLanguageService.DefinitionTarget;

/** Results from one captured project view. The coordinator owns all revision checks. */
final class CodeReferences extends BorderPane {
    private record Row(String text, DefinitionTarget target) {
        @Override
        public String toString() {
            return text;
        }
    }

    private final TreeView<Row> tree = new TreeView<>();
    private final TreeItem<Row> root = new TreeItem<>();
    private final Label status = new Label();
    private final Button cancel = new Button();
    private final Button refresh = new Button();
    private boolean stale;

    CodeReferences(
            Consumer<DefinitionTarget> navigate, Runnable cancelSearch, Runnable refreshSearch) {
        Objects.requireNonNull(navigate);
        setId("code-references-panel");
        getStyleClass().add("code-navigation");
        status.setId("code-references-status");
        status.setWrapText(true);
        cancel.setId("code-references-cancel");
        refresh.setId("code-references-refresh");
        cancel.setOnAction(event -> cancelSearch.run());
        refresh.setOnAction(event -> refreshSearch.run());
        setTop(new HBox(8, status, cancel, refresh));
        tree.setId("code-references-tree");
        tree.setRoot(root);
        tree.setShowRoot(false);
        tree.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                activate(navigate);
                event.consume();
            }
        });
        tree.setOnMouseClicked(event -> {
            if (event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2)
                activate(navigate);
        });
        setCenter(tree);
    }

    boolean ownsResultFocus(javafx.scene.Node focusOwner) {
        for (var node = focusOwner; node != null; node = node.getParent()) {
            if (node == tree) return true;
        }
        return false;
    }

    private void activate(Consumer<DefinitionTarget> navigate) {
        var selected = tree.getSelectionModel().getSelectedItem();
        if (!stale
                && selected != null
                && selected.getValue() != null
                && selected.getValue().target() != null)
            navigate.accept(selected.getValue().target());
    }

    void show(
            String message,
            String declarationHeading,
            String usagesHeading,
            List<DefinitionTarget> declarations,
            List<DefinitionTarget> usages,
            boolean searching,
            boolean stale,
            String cancelText,
            String refreshText) {
        this.stale = stale;
        status.setText(message);
        status.setAccessibleText(message);
        cancel.setText(cancelText);
        cancel.setDisable(!searching);
        refresh.setText(refreshText);
        refresh.setDisable(searching || !stale);
        root.getChildren().clear();
        var linesBySource = new LinkedHashMap<String, String[]>();
        if (!declarations.isEmpty()) {
            var section = new TreeItem<>(new Row(declarationHeading, null));
            for (var target : declarations) section.getChildren().add(item(target, linesBySource));
            section.setExpanded(true);
            root.getChildren().add(section);
        }
        var section = new TreeItem<>(new Row(usagesHeading, null));
        var groups = new LinkedHashMap<String, TreeItem<Row>>();
        for (var target : usages) {
            var group =
                    groups.computeIfAbsent(
                            target.id(),
                            ignored -> {
                                var entry = new TreeItem<>(new Row(target.path(), null));
                                entry.setExpanded(true);
                                section.getChildren().add(entry);
                                return entry;
                            });
            group.getChildren().add(item(target, linesBySource));
        }
        section.setExpanded(true);
        root.getChildren().add(section);
    }

    private static TreeItem<Row> item(
            DefinitionTarget target, java.util.Map<String, String[]> linesBySource) {
        var lines =
                linesBySource.computeIfAbsent(
                        target.id(),
                        ignored ->
                                target.text()
                                        .replace("\r\n", "\n")
                                        .replace('\r', '\n')
                                        .split("\n", -1));
        int line = target.start().line();
        var excerpt = line >= 0 && line < lines.length ? lines[line].strip() : "";
        return new TreeItem<>(
                new Row(
                        (line + 1) + ":" + (target.start().character() + 1) + "  " + excerpt,
                        target));
    }
}
