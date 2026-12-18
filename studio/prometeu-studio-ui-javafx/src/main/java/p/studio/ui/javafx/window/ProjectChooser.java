package p.studio.ui.javafx.window;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import p.studio.api.project.ProjectReference;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.*;

/** Project selection only; services and asynchronous ownership belong to the coordinator. */
final class ProjectChooser extends BorderPane {
    private final ListView<ProjectReference> list = new ListView<>();
    private final Button open, forget, add, create, retry;
    private final Label message = new Label();
    private final AppearanceContext context;
    private boolean busy;
    private String messageKey;
    private Object[] messageArguments = new Object[0];

    ProjectChooser(
            AppearanceContext context,
            Consumer<Path> opening,
            Runnable adding,
            Runnable creating,
            Consumer<ProjectReference> forgetting,
            Runnable retryCleanup) {
        this.context = context;
        context.attach(this);
        setId("project-chooser");
        list.setId("known-projects");
        list.setPrefHeight(280);
        list.setMinHeight(220);
        context.attach(list);
        list.setPlaceholder(new StudioText(context, "projects.empty"));
        list.setCellFactory(ignored ->
                new ListCell<>() {
                    @Override
                    protected void updateItem(ProjectReference item, boolean empty) {
                        super.updateItem(item, empty);
                        setText(null);
                        setGraphic(null);
                        if (empty || item == null) return;
                        Label name = new Label(item.name());
                        name.getStyleClass().add("studio-title");
                        name.setWrapText(true);
                        Label details =
                                new Label(
                                        context.text(
                                                "projects.details",
                                                item.version(),
                                                item.languageId(),
                                                item.stdlibVersion()));
                        details.setWrapText(true);
                        Label path = new Label(item.rootPath().toString());
                        path.setWrapText(true);
                        VBox row = new VBox(6, name, details, path);
                        row.setMinWidth(0);
                        row.prefWidthProperty().bind(list.widthProperty().subtract(64));
                        setGraphic(row);
                        setAccessibleText(
                                item.name() + " · " + details.getText() + " · " + path.getText());
                    }
                });
        context.observe(list::refresh);
        Runnable selected =
                () -> {
                    var ref = list.getSelectionModel().getSelectedItem();
                    if (!busy && ref != null) opening.accept(ref.rootPath());
                };
        open = action(context, "projects.open", "open-project", selected);
        forget =
                action(
                        context,
                        "projects.forget",
                        "forget-project",
                        () -> {
                            var ref = list.getSelectionModel().getSelectedItem();
                            if (ref != null) forgetting.accept(ref);
                        });
        add = action(context, "projects.add", "add-project", adding);
        create = action(context, "projects.new", "new-project", creating);
        retry = action(context, "projects.retryCleanup", "retry-cleanup", retryCleanup);
        retry.setVisible(false);
        retry.setManaged(false);
        list.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> refresh());
        list.setOnMouseClicked(event -> {
            if (event.getClickCount() == 2) selected.run();
        });
        list.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                selected.run();
                event.consume();
            }
        });
        FlowPane actions = new FlowPane(12, 12, open, add, create, forget, retry);
        VBox content =
                new VBox(18, new StudioText(context, "projects.title").title(), list, actions);
        VBox.setVgrow(list, Priority.ALWAYS);
        StudioPanel frame = new StudioPanel(content);
        frame.setId("projects-frame");
        frame.getStyleClass().add("studio-window-panel");
        VBox layout = new VBox(frame);
        layout.setPadding(new Insets(18));
        VBox.setVgrow(frame, Priority.ALWAYS);
        layout.setMinHeight(Region.USE_PREF_SIZE);
        ScrollPane page = new ScrollPane(layout);
        page.setFitToWidth(true);
        page.setFitToHeight(true);
        page.setId("launcher-scroll");
        setCenter(page);
        message.setId("launcher-notice");
        message.setWrapText(true);
        message.visibleProperty().bind(message.textProperty().isNotEmpty());
        message.managedProperty().bind(message.visibleProperty());
        setBottom(message);
        BorderPane.setMargin(message, new Insets(0, 18, 18, 18));
        context.observe(() -> {
            if (messageKey != null) message.setText(context.text(messageKey, messageArguments));
        });
        refresh();
    }

    private Button action(AppearanceContext context, String key, String id, Runnable action) {
        Button button = new StudioButton(context, key, false);
        button.setId(id);
        button.setOnAction(e -> action.run());
        return button;
    }

    void projects(List<ProjectReference> projects, Path selection) {
        list.getItems().setAll(projects);
        var selected =
                projects.stream()
                        .filter(p -> p.rootPath().equals(selection))
                        .findFirst()
                        .orElse(null);
        if (selected != null) list.getSelectionModel().select(selected);
        else if (!projects.isEmpty()) list.getSelectionModel().selectFirst();
        refresh();
    }

    void busy(boolean busy) {
        this.busy = busy;
        refresh();
    }

    private void refresh() {
        boolean empty = list.getSelectionModel().getSelectedItem() == null;
        open.setDisable(busy || empty);
        forget.setDisable(busy || empty);
        add.setDisable(busy);
        create.setDisable(busy);
        list.setDisable(busy);
    }

    void message(String text, boolean cleanupRequired) {
        messageKey = null;
        message.setText(text);
        retry.setVisible(cleanupRequired);
        retry.setManaged(cleanupRequired);
    }

    void feedback(String key, boolean cleanupRequired, Object... arguments) {
        message(context.text(key, arguments), cleanupRequired);
        messageKey = key;
        messageArguments = arguments.clone();
    }
}
