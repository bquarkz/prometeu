package p.studio.ui.javafx.arenas;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.*;
import javafx.stage.Popup;
import javafx.stage.Screen;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.text.TextContentRenderer;
import p.studio.api.project.ArenaBehaviourProvider.Schema;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class BehaviourPicker extends Popup {
    private static final Parser MARKDOWN = Parser.builder().build();
    private static final TextContentRenderer TEXT = TextContentRenderer.builder().build();

    private record Choice(String name, String description, String fields) {
        boolean matches(String query) {
            return (name + "\n" + description + "\n" + fields)
                    .toLowerCase(Locale.ROOT)
                    .contains(query);
        }
    }

    private final AppearanceContext context;
    private final TextField search = new TextField();
    private final ListView<Choice> results = new ListView<>();
    private final Label empty = new Label();
    private final Label name = new Label();
    private final Label description = new Label();
    private final Label fields = new Label();
    private final ScrollPane details;
    private final Button add = new Button();
    private final VBox panel;
    private List<Choice> choices = List.of();
    private String emptyMessage = "arenas.loading";

    BehaviourPicker(AppearanceContext context, String objectName, Consumer<String> attach) {
        this.context = context;
        var title = new Label(context.text("arenas.chooseFor", objectName));
        title.getStyleClass().add("behaviour-picker-title");
        search.setId("behaviour-search");
        search.setPromptText(context.text("arenas.findBehaviour"));
        search.setAccessibleText(search.getPromptText());
        var searchBar = new HBox(ArenaIcon.of("search", context), search);
        searchBar.setAlignment(Pos.CENTER_LEFT);
        searchBar.getStyleClass().add("behaviour-search-bar");
        HBox.setHgrow(search, Priority.ALWAYS);
        results.setId("behaviour-results");
        results.setAccessibleText(context.text("arenas.behaviours"));
        results.setPlaceholder(empty);
        empty.setWrapText(true);
        empty.setText(context.text(emptyMessage));
        results.setCellFactory(view ->
                new ListCell<>() {
                    final Region icon = ArenaIcon.of("script", context);

                    @Override
                    protected void updateItem(Choice value, boolean blank) {
                        super.updateItem(value, blank);
                        setText(blank || value == null ? null : value.name());
                        setGraphic(blank || value == null ? null : icon);
                    }

                    {
                        setOnMouseClicked(e -> {
                            if (!isEmpty()
                                    && e.getButton() == MouseButton.PRIMARY
                                    && e.getClickCount() == 2) add.fire();
                        });
                    }
                });
        name.getStyleClass().add("behaviour-picker-title");
        description.setId("behaviour-description");
        description.setWrapText(true);
        fields.setWrapText(true);
        fields.getStyleClass().add("arena-caption");
        fields.managedProperty().bind(fields.visibleProperty());
        var content = new VBox(4, name, description, fields);
        content.getStyleClass().add("behaviour-details");
        details = new ScrollPane(content);
        details.setFitToWidth(true);
        details.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        add.setId("behaviour-confirm");
        add.setText(context.text("arenas.attachBehaviour"));
        add.setGraphic(ArenaIcon.of("plus", context));
        add.getStyleClass().add("arena-apply");
        var footer = new HBox(add);
        footer.setAlignment(Pos.CENTER_RIGHT);
        panel = new VBox(title, searchBar, results, details, footer);
        panel.setId("behaviour-picker");
        panel.getStyleClass().add("behaviour-picker");
        context.attach(panel);
        getContent().add(panel);
        setAutoHide(true);
        setHideOnEscape(true);
        setOnHidden(e -> context.close());
        add.disableProperty().bind(results.getSelectionModel().selectedItemProperty().isNull());
        add.setOnAction(e -> {
            var selected = results.getSelectionModel().getSelectedItem();
            if (selected == null) return;
            hide();
            attach.accept(selected.name());
        });
        results.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, old, selected) -> describe(selected));
        search.textProperty().addListener((o, old, query) -> filter());
        search.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.DOWN && !results.getItems().isEmpty()) {
                results.requestFocus();
                e.consume();
            }
        });
        panel.addEventFilter(
                KeyEvent.KEY_PRESSED,
                e -> {
                    if (e.getCode() == KeyCode.ENTER) {
                        add.fire();
                        e.consume();
                    } else if (e.getCode() == KeyCode.ESCAPE) {
                        hide();
                        e.consume();
                    }
                });
        describe(null);
    }

    void open(Button anchor) {
        var bounds = anchor.localToScreen(anchor.getBoundsInLocal());
        var screen =
                Screen.getScreensForRectangle(
                                bounds.getMinX(),
                                bounds.getMinY(),
                                bounds.getWidth(),
                                bounds.getHeight())
                        .stream()
                        .findFirst()
                        .orElse(Screen.getPrimary())
                        .getVisualBounds();
        double scale = context.settings().scale();
        double width = Math.min(448 * scale, screen.getWidth() - 12);
        double height = Math.min(440 * scale, screen.getHeight() - 12);
        panel.setPrefSize(width, height);
        double detailHeight = Math.min(144 * scale, height / 3);
        details.setMinHeight(detailHeight);
        details.setPrefHeight(detailHeight);
        results.setPrefHeight(110 * scale);
        results.setMinHeight(0);
        VBox.setVgrow(results, Priority.ALWAYS);
        double y = bounds.getMaxY() + 4;
        if (y + height > screen.getMaxY()) y = bounds.getMinY() - height - 4;
        show(anchor, bounds.getMaxX() - width, y);
        Platform.runLater(() -> {
            if (isShowing()) search.requestFocus();
        });
    }

    void populate(Map<String, Schema> catalog, Predicate<String> attached) {
        var locale = context.settings().language().locale();
        choices =
                catalog.entrySet().stream()
                        .filter(entry -> !attached.test(entry.getKey()))
                        .sorted(Map.Entry.comparingByKey())
                        .map(entry -> {
                            var schema = entry.getValue();
                            var labels =
                                    schema.fields().entrySet().stream()
                                            .map(f -> f.getValue().label(locale, f.getKey()))
                                            .collect(Collectors.joining(", "));
                            return new Choice(
                                    entry.getKey(),
                                    TEXT.render(MARKDOWN.parse(schema.documentation())).strip(),
                                    labels);
                        })
                        .toList();
        emptyMessage =
                catalog.isEmpty() ? "arenas.noDeclaredBehaviours" : "arenas.noAvailableBehaviours";
        filter();
    }

    private void filter() {
        var query = search.getText().strip().toLowerCase(Locale.ROOT);
        var previous = results.getSelectionModel().getSelectedItem();
        results.getItems().setAll(choices.stream().filter(c -> c.matches(query)).toList());
        empty.setText(context.text(choices.isEmpty() ? emptyMessage : "arenas.noBehaviourMatches"));
        if (previous != null && results.getItems().contains(previous))
            results.getSelectionModel().select(previous);
        else results.getSelectionModel().selectFirst();
    }

    private void describe(Choice choice) {
        details.setVvalue(0);
        name.setText(choice == null ? "" : choice.name());
        description.setText(
                choice == null
                        ? ""
                        : choice.description().isBlank()
                                ? context.text("arenas.noBehaviourDoc")
                                : choice.description());
        fields.setVisible(choice != null && !choice.fields().isEmpty());
        fields.setText(
                choice == null ? "" : context.text("arenas.behaviourFields", choice.fields()));
    }
}
