package p.studio.ui.javafx.assets;

import java.util.function.Consumer;
import java.util.function.Function;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import p.studio.ui.javafx.appearance.AppearanceContext;

final class AssetUsesPane<B> extends VBox {
    final ListView<B> banks = new ListView<>();

    AssetUsesPane(
            AssetsTab browser,
            AppearanceContext context,
            Function<B, String> address,
            Consumer<B> open) {
        super(8);
        var title = new Label();
        var empty = new Label();
        context.bindText(title, "assets.uses");
        context.bindText(empty, "assets.noUses");
        banks.setPlaceholder(empty);
        banks.setId("assets-uses");
        banks.getStyleClass().add("asset-list");
        banks.setCellFactory(view ->
                new ListCell<>() {
                    {
                        if (open != null)
                            setOnMouseClicked(event -> {
                                if (event.getButton() == MouseButton.PRIMARY
                                        && event.getClickCount() == 2
                                        && !isEmpty()) {
                                    open.accept(getItem());
                                    event.consume();
                                }
                            });
                    }

                    @Override
                    protected void updateItem(B bank, boolean empty) {
                        super.updateItem(bank, empty);
                        setText(empty || bank == null ? null : address.apply(bank));
                    }
                });
        getChildren().addAll(title, banks);
        setVgrow(banks, Priority.ALWAYS);
        browser.sizeSidebar(this);
    }
}
