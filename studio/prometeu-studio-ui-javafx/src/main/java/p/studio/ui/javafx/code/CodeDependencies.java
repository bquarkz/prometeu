package p.studio.ui.javafx.code;

import java.util.List;
import java.util.function.Consumer;
import javafx.beans.value.ChangeListener;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class CodeDependencies extends BorderPane {
    enum Kind {
        DIRECT,
        TRANSITIVE,
        SDK
    }

    enum Operation {
        IDLE,
        RUNNING,
        CANCELLED,
        SUCCEEDED,
        FAILED
    }

    record Entry(
            String id,
            String name,
            Kind kind,
            String declaration,
            String origin,
            String effective,
            List<String> requiredBy,
            String detail,
            CodeDocuments.Document document) {
        Entry {
            requiredBy = List.copyOf(requiredBy);
        }
    }

    private final AppearanceContext appearance;
    private final ListView<Entry> entries = new ListView<>();
    private final Label unavailable = new Label();
    private final Label declaration = new Label();
    private final Label origin = new Label();
    private final Label effective = new Label();
    private final Label requiredBy = new Label();
    private final Label detail = new Label();
    private final Label operationStatus = new Label();
    private final Label ownerUnavailable = new Label();
    private final Label sourceUnavailable = new Label();
    private final Button openSource = new Button();
    private final Button openOwner = new Button();
    private final Button cancel = new Button();
    private final ProgressIndicator progress = new ProgressIndicator();
    private final VBox details = new VBox();
    private final VBox operationPane = new VBox();
    private final VBox content = new VBox();
    private final ScrollPane scroll = new ScrollPane();
    private final boolean opensOwner;
    private Operation operation = Operation.IDLE;
    private Runnable cancelAction;
    private String operationLibrary;

    CodeDependencies(AppearanceContext appearance, Consumer<CodeDocuments.Document> open) {
        this(appearance, open, null);
    }

    CodeDependencies(
            AppearanceContext appearance,
            Consumer<CodeDocuments.Document> open,
            Consumer<Entry> openProject) {
        this.appearance = appearance;
        opensOwner = openProject != null;
        setId("code-dependencies");
        setMinSize(0, 0);
        getStyleClass().add("code-navigation");

        entries.setId("code-dependencies-list");
        entries.getStyleClass().add("code-dependencies-list");
        entries.setCellFactory(view ->
                new ListCell<>() {
                    @Override
                    protected void updateItem(Entry item, boolean empty) {
                        super.updateItem(item, empty);
                        setText(
                                empty || item == null
                                        ? null
                                        : appearance.text(
                                                "code.dependencies.entry",
                                                item.name(),
                                                appearance.text(
                                                        switch (item.kind()) {
                                                            case DIRECT ->
                                                                    "code.dependencies.kind.direct";
                                                            case TRANSITIVE ->
                                                                    "code.dependencies.kind.transitive";
                                                            case SDK ->
                                                                    "code.dependencies.kind.sdk";
                                                        })));
                    }
                });

        addField("declaration", declaration);
        addField("origin", origin);
        addField("effective", effective);
        addField("requiredBy", requiredBy);
        addField("detail", detail);

        setupButton(openSource, "openSource");
        setupButton(openOwner, "openOwner");
        setupButton(cancel, "cancel");

        openSource.setOnAction(event -> {
            var entry = entries.getSelectionModel().getSelectedItem();
            if (entry != null && entry.document() != null) {
                var document = entry.document();
                open.accept(
                        new CodeDocuments.Document(
                                document.id(),
                                document.path(),
                                document.origin(),
                                document.language(),
                                document.text(),
                                true));
            }
        });
        if (opensOwner) {
            openOwner.setOnAction(event -> {
                var entry = entries.getSelectionModel().getSelectedItem();
                if (entry != null && entry.origin() != null && !entry.origin().isBlank()) {
                    openProject.accept(entry);
                }
            });
        }
        cancel.setOnAction(event -> {
            if (cancelAction != null && operation == Operation.RUNNING) {
                cancelAction.run();
            }
        });

        statusLabel(unavailable, "unavailable");
        statusLabel(sourceUnavailable, "openSourceUnavailable");
        statusLabel(ownerUnavailable, "openOwnerUnavailable");
        statusLabel(operationStatus, "operation");
        appearance.bindText(unavailable, "code.dependencies.unavailable.detail");
        appearance.bindText(sourceUnavailable, "code.dependencies.openSourceUnavailable");
        appearance.bindText(ownerUnavailable, "code.dependencies.openOwnerUnavailable");
        progress.setMaxSize(22, 22);
        progress.setFocusTraversable(false);

        details.getStyleClass().add("code-dependencies-details");
        details.getChildren().addAll(openSource, sourceUnavailable, openOwner, ownerUnavailable);
        operationPane.getStyleClass().add("code-dependencies-operation");
        operationPane.getChildren().addAll(operationStatus, progress, cancel);
        content.getChildren().setAll(unavailable, entries, operationPane, details);
        content.getStyleClass().add("code-dependencies-content");
        scroll.setId("code-dependencies-scroll");
        scroll.setFitToWidth(true);
        scroll.setContent(content);
        scroll.setMinSize(0, 0);
        setCenter(scroll);

        ChangeListener<Entry> selection = (observable, before, after) -> refreshDetails();
        entries.getSelectionModel().selectedItemProperty().addListener(selection);
        appearance.onClose(() -> {
            entries.getSelectionModel().selectedItemProperty().removeListener(selection);
            entries.setCellFactory(null);
            entries.getItems().clear();
            openSource.setOnAction(null);
            openOwner.setOnAction(null);
            cancel.setOnAction(null);
            cancelAction = null;
        });
        appearance.observe(() -> {
            entries.setAccessibleText(appearance.text("code.dependencies"));
            entries.refresh();
            refreshDetails();
            refreshOperation();
        });
        show(List.of());
    }

    void show(List<Entry> dependencies) {
        var selected = entries.getSelectionModel().getSelectedItem();
        entries.getItems().setAll(dependencies);
        boolean available = !dependencies.isEmpty();
        setShown(entries, available);
        setShown(unavailable, !available);
        if (available) {
            int selection = 0;
            if (selected != null) {
                for (int i = 0; i < dependencies.size(); i++) {
                    if (dependencies.get(i).id().equals(selected.id())) {
                        selection = i;
                        break;
                    }
                }
            }
            entries.getSelectionModel().clearAndSelect(selection);
        }
        refreshDetails();
    }

    void focusNavigation() {
        if (entries.isVisible()) {
            entries.requestFocus();
        } else {
            unavailable.requestFocus();
        }
    }

    void addPreviewAction(Button action) {
        action.setWrapText(true);
        content.getChildren().add(content.getChildren().indexOf(operationPane), action);
    }

    /** Preview-provided status and cancellation callback. */
    void showOperation(Operation status, String library, Runnable onCancel) {
        operation = status;
        operationLibrary = library;
        cancelAction = status == Operation.RUNNING ? onCancel : null;
        refreshOperation();
    }

    private void addField(String key, Label value) {
        var title = new Label();
        title.getStyleClass().add("code-dependencies-field");
        title.setWrapText(true);
        appearance.bindText(title, "code.dependencies.field." + key);
        statusLabel(value, key);
        title.setLabelFor(value);
        details.getChildren().addAll(title, value);
    }

    private void statusLabel(Label label, String id) {
        label.setId("code-dependencies-" + id);
        label.setWrapText(true);
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        label.setFocusTraversable(true);
    }

    private void setupButton(Button button, String key) {
        button.setId("code-dependencies-" + key);
        button.getStyleClass().add("code-action");
        button.setWrapText(true);
        appearance.bindText(button, "code.dependencies." + key);
    }

    private void refreshDetails() {
        var selected = entries.getSelectionModel().getSelectedItem();
        setShown(details, selected != null);
        if (selected == null) {
            return;
        }

        showValue(declaration, selected.declaration());
        showValue(origin, selected.origin());
        showValue(effective, selected.effective());
        showValue(requiredBy, String.join("\n", selected.requiredBy()));
        showValue(detail, selected.detail());

        boolean hasSource = selected.document() != null;
        boolean hasOwner = opensOwner && selected.origin() != null && !selected.origin().isBlank();
        openSource.setDisable(!hasSource);
        openOwner.setDisable(!hasOwner);
        setShown(sourceUnavailable, !hasSource);
        setShown(ownerUnavailable, !hasOwner);
    }

    private void showValue(Label label, String text) {
        label.setText(
                text == null || text.isBlank()
                        ? appearance.text("code.dependencies.noValue")
                        : text);
    }

    private void refreshOperation() {
        setShown(operationPane, operation != Operation.IDLE);
        boolean running = operation == Operation.RUNNING;
        setShown(progress, running);
        setShown(cancel, running && cancelAction != null);
        String result =
                switch (operation) {
                    case IDLE -> "";
                    case RUNNING -> appearance.text("code.dependencies.operation.running");
                    case CANCELLED -> appearance.text("code.dependencies.operation.cancelled");
                    case SUCCEEDED -> appearance.text("code.dependencies.operation.succeeded");
                    case FAILED -> appearance.text("code.dependencies.operation.failed");
                };
        operationStatus.setText(
                operationLibrary == null
                        ? result
                        : appearance.text(
                                "code.dependencies.operation.library", operationLibrary, result));
        progress.setAccessibleText(operationStatus.getText());
    }

    private static void setShown(Node node, boolean shown) {
        node.setManaged(shown);
        node.setVisible(shown);
    }
}
