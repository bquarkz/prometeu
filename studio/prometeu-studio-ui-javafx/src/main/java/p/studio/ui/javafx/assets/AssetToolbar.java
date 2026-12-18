package p.studio.ui.javafx.assets;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import p.assets.AssetNamespace;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;

/** Common workarea commands, with a slot for type-specific import and selection tools. */
final class AssetToolbar<B> extends FlowPane {
    final Button refresh;
    private final MenuButton destinations = new MenuButton();
    private final Function<B, String> bankLabel;
    private final Consumer<B> append;
    final Button create;
    private final AppearanceContext context;
    private final HBox source = group();
    private final HBox selection = group();

    AssetToolbar(AppearanceContext context, Function<B, String> bankLabel, Consumer<B> append) {
        super(8, 4);
        this.context = context;
        this.bankLabel = bankLabel;
        this.append = append;
        setId("assets-toolbar");
        getStyleClass().add("code-toolbar");
        refresh = sourceCommand("assets-refresh", "assets.refresh", CodeIcon.REFRESH);
        create = button("assets-create-bank", "assets.createBank", CodeIcon.NEW);
        destinations.setId("assets-destinations");
        destinations.getStyleClass().addAll("studio-compact-action", "studio-command-menu");
        context.bindText(destinations, "assets.destination");
        destinations.setDisable(true);
        var banks = group();
        banks.getChildren().addAll(destinations, create);
        getChildren().addAll(source, selection, banks);
        selection.managedProperty().bind(selection.visibleProperty());
        selection.setVisible(false);
    }

    void clearDestinations() {
        destinations.hide();
        destinations.setDisable(true);
        destinations.getItems().clear();
    }

    void showDestinations(List<B> banks) {
        showDestinations(banks, bankLabel);
    }

    void showDestinations(List<B> banks, Function<B, String> label) {
        destinations
                .getItems()
                .setAll(
                        banks.stream()
                                .map(bank -> {
                                    var item = new MenuItem(label.apply(bank));
                                    item.setOnAction(event -> append.accept(bank));
                                    return item;
                                })
                                .toList());
        destinations.setDisable(banks.isEmpty());
    }

    private static HBox group() {
        var box = new HBox();
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().add("code-toolbar-group");
        return box;
    }

    private Button button(String id, String label, CodeIcon icon) {
        var button = new Button();
        button.setId(id);
        StudioIconButton.configure(button, icon, context, label);
        return button;
    }

    Button sourceCommand(String id, String label, CodeIcon icon) {
        var command = button(id, label, icon);
        source.getChildren().add(command);
        return command;
    }

    Button selectionCommand(String id, String label, CodeIcon icon) {
        var command = button(id, label, icon);
        selection.getChildren().add(command);
        selection.setVisible(true);
        return command;
    }

    Optional<String> bankName(AssetNamespace family) {
        var dialog = new TextInputDialog();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle(context.text("assets.createBank"));
        dialog.setContentText(family.addressPrefix());
        dialog.setHeaderText(context.text("assets.bankName"));
        try (var theme = context.child()) {
            theme.attach(dialog.getDialogPane());
            return dialog.showAndWait().map(String::strip).filter(name -> !name.isEmpty());
        }
    }
}
