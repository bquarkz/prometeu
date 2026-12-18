package p.studio.ui.javafx.data;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import p.assets.AssetNamespace;
import p.assets.DataModel;
import p.studio.api.assets.ProjectData;
import p.studio.api.session.ProjectSession;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;
import p.studio.ui.javafx.components.StudioTabs;

public final class DataTab extends Tab implements StudioTabs.NavigationGuard {
    private final AppearanceContext context;
    private final ProjectData service;
    private final Executor worker;
    private final Consumer<Throwable> report;
    private final String projectName;
    private final SimpleStringProperty footer = new SimpleStringProperty();
    private final javafx.collections.ObservableList<ProjectData.Entry> entries =
            FXCollections.observableArrayList();
    private final FilteredList<ProjectData.Entry> filtered = new FilteredList<>(entries);
    private final ListView<ProjectData.Entry> hierarchy = new ListView<>(filtered);
    private final TextField search = new TextField();
    private final ListView<String> uses = new ListView<>();
    private final StackPane work = new StackPane();
    private final Button add = new Button(), save = new Button(), cancel = new Button();
    private final Map<String, TextField> inputs = new LinkedHashMap<>();
    private ProjectData.Catalog catalog = new ProjectData.Catalog(List.of(), List.of());
    private ProjectData.Document document;
    private DataModel model;
    private String newName;
    private boolean dirty, saving, loading, filling;
    private long generation;

    public DataTab(
            AppearanceContext context,
            ProjectSession session,
            Executor worker,
            Consumer<Throwable> report) {
        this.context = context;
        this.worker = worker;
        this.report = report;
        service = session.data().orElse(null);
        projectName = session.projectReference().name();
        footer.set(projectName);
        setId("data-tab");
        setUserData("DATA");
        setClosable(false);
        var leftTitle = new Label();
        var usedTitle = new Label();
        context.observe(() -> {
            setText(context.text("data.title"));
            leftTitle.setText(context.text("data.instances"));
            search.setPromptText(context.text("data.search"));
            usedTitle.setText(context.text("assets.uses"));
        });
        var header = new BorderPane(leftTitle);
        header.setRight(add);
        search.setId("data-search");
        search.getStyleClass().add("studio-field");
        search.textProperty()
                .addListener((o, previous, text) -> {
                    String term = text.strip().toLowerCase(Locale.ROOT);
                    filtered.setPredicate(
                            entry -> entry.address().toLowerCase(Locale.ROOT).contains(term));
                });
        var left = panel(new VBox(6, header, search), hierarchy);
        var right = panel(usedTitle, uses);
        hierarchy.setId("data-hierarchy");
        uses.setId("data-uses");
        uses.setPlaceholder(new Label(""));
        for (var list : List.of(hierarchy, uses)) list.getStyleClass().add("asset-list");
        work.setId("data-workarea");
        work.setPadding(new Insets(12));
        var layout = new GridPane();
        for (int percent : new int[] {25, 50, 25}) {
            var col = new ColumnConstraints();
            col.setPercentWidth(percent);
            layout.getColumnConstraints().add(col);
        }
        var row = new RowConstraints();
        row.setVgrow(Priority.ALWAYS);
        layout.getRowConstraints().add(row);
        layout.addRow(0, left, work, right);
        setContent(layout);
        configure(add, CodeIcon.ADD, "data.new", "data-new", this::create);
        configure(save, CodeIcon.SAVE, "banks.saveAtlas", "data-save", this::save);
        configure(cancel, CodeIcon.UNDO, "banks.cancelAtlas", "data-cancel", this::rollback);
        hierarchy
                .getSelectionModel()
                .selectedItemProperty()
                .addListener((o, old, selected) -> {
                    if (filling) return;
                    if (selected != null) open(selected);
                    else if (!dirty && !saving) {
                        ++generation;
                        loading = false;
                        clear();
                        actions();
                    }
                });
        selectedProperty()
                .addListener((o, old, selected) -> {
                    if (selected && service != null && !dirty) refresh();
                });
        context.onClose(() -> generation++);
        actions();
    }

    private static VBox panel(javafx.scene.Node header, ListView<?> list) {
        var box = new VBox(8, header, list);
        box.setMinWidth(0);
        box.setPadding(new Insets(10));
        VBox.setVgrow(list, Priority.ALWAYS);
        return box;
    }

    private void configure(Button button, CodeIcon icon, String key, String id, Runnable action) {
        StudioIconButton.configure(button, icon, context, key);
        button.setId(id);
        button.setOnAction(e -> action.run());
    }

    public ReadOnlyStringProperty footerInformationProperty() {
        return footer;
    }

    private void actions() {
        add.setDisable(service == null || loading || saving || dirty || catalog.models().isEmpty());
        hierarchy.setDisable(saving || dirty);
        search.setDisable(saving || dirty);
        save.setDisable(saving || !dirty || values() == null);
        cancel.setDisable(saving || !dirty);
    }

    private <T> void run(
            long ticket, Supplier<T> read, Consumer<T> success, Consumer<Throwable> failure) {
        CompletableFuture.supplyAsync(read, worker)
                .whenComplete((value, error) ->
                        Platform.runLater(() -> {
                            if (generation != ticket || context.isClosed()) return;
                            if (error == null) success.accept(value);
                            else
                                failure.accept(
                                        error instanceof CompletionException
                                                        && error.getCause() != null
                                                ? error.getCause()
                                                : error);
                        }));
    }

    private void clear() {
        inputs.clear();
        model = null;
        newName = null;
        document = null;
        dirty = false;
        uses.getItems().clear();
        work.getChildren().clear();
        footer.set(projectName);
    }

    private void refresh() {
        long ticket = ++generation;
        clear();
        filling = true;
        entries.clear();
        filling = false;
        loading = true;
        spin();
        actions();
        run(
                ticket,
                service::catalog,
                found -> {
                    loading = false;
                    catalog = found;
                    entries.setAll(found.entries());
                    work.getChildren().clear();
                    if (found.models().isEmpty())
                        work.getChildren().add(new Label(context.text("data.noModels")));
                    actions();
                },
                this::loadFailed);
    }

    private void loadFailed(Throwable failure) {
        loading = false;
        clear();
        actions();
        report.accept(failure);
    }

    private void spin() {
        var spinner = new ProgressIndicator();
        spinner.setMaxSize(36, 36);
        work.getChildren().setAll(spinner);
    }

    private void open(ProjectData.Entry entry) {
        long ticket = ++generation;
        clear();
        loading = true;
        spin();
        actions();
        run(
                ticket,
                () -> service.open(entry),
                loaded -> {
                    loading = false;
                    document = loaded;
                    model =
                            catalog.models().stream()
                                    .filter(m -> m.name().equals(entry.model()))
                                    .findFirst()
                                    .orElseThrow();
                    render(loaded.values());
                    footer.set(projectName + " / " + entry.address());
                    run(
                            ticket,
                            () -> service.uses(entry),
                            names -> uses.getItems().setAll(names),
                            report);
                },
                this::loadFailed);
    }

    private void create() {
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(work.getScene().getWindow());
        dialog.setTitle(context.text("data.new"));
        var types = new ComboBox<String>();
        types.setId("data-new-model");
        types.getItems().setAll(catalog.models().stream().map(DataModel::name).toList());
        types.getSelectionModel().selectFirst();
        var name = new TextField();
        name.setId("data-new-name");
        var pane = dialog.getDialogPane();
        pane.setContent(
                new VBox(
                        8,
                        new Label(context.text("data.model")),
                        types,
                        new HBox(4, new Label(AssetNamespace.ROM.addressPrefix()), name)));
        pane.getButtonTypes().setAll(ButtonType.OK, ButtonType.CANCEL);
        var ok = pane.lookupButton(ButtonType.OK);
        Runnable check =
                () -> {
                    try {
                        String address =
                                AssetNamespace.ROM.address(
                                        AssetNamespace.ROM.authoringFolder(name.getText()));
                        ok.setDisable(
                                catalog.entries().stream()
                                        .anyMatch(e ->
                                                AssetNamespace.overlaps(e.address(), address)));
                    } catch (IllegalArgumentException invalid) {
                        ok.setDisable(true);
                    }
                };
        name.textProperty().addListener((o, a, b) -> check.run());
        check.run();
        try (var theme = context.child()) {
            theme.attach(pane);
            if (dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        }
        ++generation;
        hierarchy.getSelectionModel().clearSelection();
        clear();
        newName = name.getText().strip();
        model =
                catalog.models().stream()
                        .filter(m -> m.name().equals(types.getValue()))
                        .findFirst()
                        .orElseThrow();
        dirty = true;
        render(model.initialValues());
        footer.set(
                projectName
                        + " / "
                        + AssetNamespace.ROM.address(AssetNamespace.ROM.authoringFolder(newName)));
    }

    private void render(Map<String, Object> stored) {
        inputs.clear();
        var title = new Label(model.name());
        title.getStyleClass().add("studio-title");
        var form = new GridPane();
        form.setHgap(12);
        form.setVgap(8);
        for (var field : model.fields()) {
            Object value = stored.getOrDefault(field.name(), field.initial());
            var input = new TextField(String.valueOf(value));
            input.setId("data-field-" + field.name());
            input.getStyleClass().add("studio-field");
            input.textProperty()
                    .addListener((o, a, b) -> {
                        dirty = true;
                        actions();
                    });
            GridPane.setHgrow(input, Priority.ALWAYS);
            form.addRow(inputs.size(), new Label(field.name()), input);
            inputs.put(field.name(), input);
        }
        var scroll = new ScrollPane(form);
        scroll.setFitToWidth(true);
        var tools = new HBox(6, save, cancel);
        tools.setAlignment(Pos.CENTER_LEFT);
        var content = new VBox(12, title, scroll, tools);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        work.getChildren().setAll(content);
        actions();
    }

    private Map<String, Object> values() {
        var result = new LinkedHashMap<String, Object>();
        if (model == null) return null;
        try {
            for (var field : model.fields()) {
                String text = inputs.get(field.name()).getText();
                result.put(
                        field.name(),
                        field.kind() == DataModel.Kind.STRING ? text : Integer.valueOf(text));
            }
        } catch (NumberFormatException invalid) {
            return null;
        }
        return result;
    }

    private void save() {
        var values = values();
        if (values == null || saving) return;
        long ticket = ++generation;
        var expected = document;
        var schema = model;
        var name = newName;
        saving = true;
        work.setDisable(true);
        actions();
        run(
                ticket,
                () ->
                        expected == null
                                ? service.create(name, schema, values)
                                : service.save(expected, schema, values),
                stored -> {
                    saving = false;
                    work.setDisable(false);
                    dirty = false;
                    if (expected == null) {
                        var updated = new ArrayList<>(entries);
                        updated.add(stored.entry());
                        updated.sort(Comparator.comparing(ProjectData.Entry::address));
                        catalog = new ProjectData.Catalog(catalog.models(), updated);
                        filling = true;
                        search.clear();
                        entries.setAll(updated);
                        hierarchy.getSelectionModel().select(stored.entry());
                        filling = false;
                    }
                    document = stored;
                    newName = null;
                    render(stored.values());
                    footer.set(projectName + " / " + stored.entry().address());
                    run(
                            ticket,
                            () -> service.uses(stored.entry()),
                            names -> uses.getItems().setAll(names),
                            report);
                },
                failure -> {
                    saving = false;
                    work.setDisable(false);
                    actions();
                    report.accept(failure);
                });
    }

    private void rollback() {
        if (document == null) {
            clear();
            actions();
        } else {
            dirty = false;
            render(document.values());
        }
    }

    public boolean confirmLeave() {
        if (saving) return false;
        if (!dirty) return true;
        var dialog =
                new Alert(
                        Alert.AlertType.CONFIRMATION,
                        context.text("data.discard"),
                        ButtonType.OK,
                        ButtonType.CANCEL);
        dialog.initOwner(work.getScene().getWindow());
        try (var theme = context.child()) {
            theme.attach(dialog.getDialogPane());
            return dialog.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
        }
    }

    @Override
    public void beforeLeaving(Runnable navigate) {
        if (confirmLeave()) {
            if (dirty) rollback();
            navigate.run();
        }
    }
}
