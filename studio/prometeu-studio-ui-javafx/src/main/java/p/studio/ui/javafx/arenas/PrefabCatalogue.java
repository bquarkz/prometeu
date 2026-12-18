package p.studio.ui.javafx.arenas;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import p.studio.api.project.EditorScene.Prefab;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** Project assets. Filtering the list leaves the current editing context intact. */
final class PrefabCatalogue extends VBox {
    private final TextField search = new TextField();
    private final ListView<Prefab> list = new ListView<>();
    private final Label empty = new Label();
    private final AppearanceContext context;
    private List<Prefab> assets = List.of();
    private Prefab current;
    private boolean filling;

    PrefabCatalogue(
            AppearanceContext context,
            Runnable create,
            Consumer<Prefab> remove,
            Consumer<Prefab> open) {
        this.context = context;
        setId("prefab-catalogue");
        search.setId("prefab-search");
        search.setMinWidth(0);
        search.promptTextProperty()
                .bind(context.settingsProperty().map(s -> context.text("prefabs.search")));
        search.accessibleTextProperty().bind(search.promptTextProperty());
        ArenaMenus.installTextMenu(search, context);
        var add = command("create", "plus", create);
        var delete =
                command(
                        "remove",
                        "delete",
                        () -> remove.accept(list.getSelectionModel().getSelectedItem()));
        delete.disableProperty().bind(list.getSelectionModel().selectedItemProperty().isNull());
        var tools = new HBox(3, add, delete);
        var filter = new HBox(4, ArenaIcon.of("search", context), search);
        filter.getStyleClass().add("prefab-filter");
        filter.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(search, Priority.ALWAYS);
        list.setId("prefab-list");
        list.getStyleClass().add("prefab-project-list");
        list.setMinSize(0, 0);
        list.setPlaceholder(empty);
        list.setCellFactory(view ->
                new ListCell<>() {
                    @Override
                    protected void updateItem(Prefab prefab, boolean blank) {
                        super.updateItem(prefab, blank);
                        setText(blank || prefab == null ? null : prefab.name());
                        setGraphic(
                                blank || prefab == null ? null : ArenaIcon.of("prefab", context));
                    }
                });
        list.getSelectionModel()
                .selectedItemProperty()
                .addListener((o, old, selected) -> {
                    if (!filling && selected != null) open.accept(selected);
                });
        search.textProperty().addListener((o, old, value) -> render());
        var body = new VBox(filter, list);
        VBox.setVgrow(list, Priority.ALWAYS);
        var panel = ArenasTab.panel(context, "prefabs.catalogue", body, tools);
        getChildren().add(panel);
        VBox.setVgrow(panel, Priority.ALWAYS);
        setMinSize(0, 0);
        context.observe(() ->
                empty.setText(
                        context.text(assets.isEmpty() ? "prefabs.empty" : "prefabs.noMatches")));
    }

    private Button command(String key, String glyph, Runnable run) {
        var button = new Button("", ArenaIcon.of(glyph, context));
        button.setId("prefab-" + key);
        button.getStyleClass().add("prefab-catalogue-action");
        var tip = new Tooltip();
        tip.textProperty()
                .bind(context.settingsProperty().map(s -> context.text("prefabs." + key)));
        button.setTooltip(tip);
        button.accessibleTextProperty().bind(tip.textProperty());
        button.setOnAction(e -> run.run());
        return button;
    }

    void update(List<Prefab> assets, Prefab current) {
        this.assets = List.copyOf(assets);
        select(current, false);
    }

    void select(Prefab asset, boolean reveal) {
        current = asset;
        if (reveal && asset != null && !matches(asset)) search.clear();
        render();
        if (reveal && asset != null) list.scrollTo(asset);
    }

    private boolean matches(Prefab prefab) {
        return prefab.name()
                .toLowerCase(Locale.ROOT)
                .contains(search.getText().strip().toLowerCase(Locale.ROOT));
    }

    private void render() {
        filling = true;
        try {
            list.getItems().setAll(assets.stream().filter(this::matches).toList());
            int index = list.getItems().indexOf(current);
            if (index >= 0) list.getSelectionModel().select(index);
            else list.getSelectionModel().clearSelection();
            empty.setText(context.text(assets.isEmpty() ? "prefabs.empty" : "prefabs.noMatches"));
        } finally {
            filling = false;
        }
    }
}
