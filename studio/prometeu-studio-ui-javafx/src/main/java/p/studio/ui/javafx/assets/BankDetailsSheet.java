package p.studio.ui.javafx.assets;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.StudioIconButton;

/** Common bank information; each bank type supplies its own optional subtype and extras. */
final class BankDetailsSheet extends VBox {
    record Content(
            String address,
            String name,
            String description,
            String subtypeKey,
            boolean preload,
            boolean included,
            boolean modified,
            boolean editable) {}

    private final AppearanceContext context;
    private final Button edit = new Button();
    private final Label address = new Label(), description = new Label();
    private final Label subtype = new Label(), preload = new Label(), build = new Label();
    private final Tooltip nameHint = new Tooltip();
    private final VBox properties = new VBox(3);
    private final HBox heading = new HBox(12);
    private Content content;

    BankDetailsSheet(AppearanceContext context, Runnable onEdit) {
        super(6);
        this.context = context;
        setId("banks-asset-sheet");
        edit.setId("banks-edit-details");
        StudioIconButton.configure(edit, CodeIcon.EDIT, context, "banks.editDetails");
        edit.setOnAction(event -> onEdit.run());
        address.setId("banks-address");
        address.getStyleClass().add("studio-title");
        address.setWrapText(false);
        address.setTooltip(nameHint);
        heading.setAlignment(Pos.CENTER_LEFT);
        heading.setPadding(new Insets(0, 0, 6, 0));
        heading.getChildren().setAll(edit, address);
        description.setId("banks-description");
        description.setWrapText(true);
        description.setMaxWidth(Double.MAX_VALUE);
        var descriptionScroll = new ScrollPane(description);
        descriptionScroll.setId("banks-description-scroll");
        descriptionScroll.getStyleClass().add("bank-description-scroll");
        descriptionScroll.setFitToWidth(true);
        descriptionScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        descriptionScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        descriptionScroll.setMinHeight(72);
        descriptionScroll.setPrefHeight(72);
        descriptionScroll.setMaxHeight(72);
        HBox.setHgrow(descriptionScroll, Priority.ALWAYS);
        subtype.setId("banks-details-subtype-value");
        preload.setId("banks-details-preload-value");
        build.setId("banks-details-build-value");
        properties.setId("banks-details-properties");
        for (var value : new Label[] {subtype, preload, build}) {
            value.getStyleClass().addAll("bank-tree-chip", "bank-details-chip");
            value.setAlignment(Pos.CENTER);
        }
        subtype.getStyleClass().add("bank-chip-subtype");
        preload.getStyleClass().add("bank-chip-preload");
        properties.getChildren().setAll(subtype, preload, build);
        var details = new HBox(12, properties, descriptionScroll);
        details.setAlignment(Pos.TOP_LEFT);
        getChildren().setAll(heading, details);
        context.observe(() -> {
            if (content != null) render();
        });
    }

    void setExtras(Node... extras) {
        heading.getChildren().setAll(edit, address);
        heading.getChildren().addAll(extras);
    }

    void show(Content value) {
        content = value;
        render();
    }

    void clear() {
        content = null;
        address.setText("");
        description.setText("");
        subtype.setText("");
        preload.setText("");
        build.setText("");
        edit.setDisable(true);
    }

    private void render() {
        address.setText(content.address() + (content.modified() ? " *" : ""));
        nameHint.setText(content.name());
        description.setText(content.description());
        boolean hasSubtype = content.subtypeKey() != null;
        subtype.setManaged(hasSubtype);
        subtype.setVisible(hasSubtype);
        subtype.setText(hasSubtype ? context.text(content.subtypeKey()) : "");
        preload.setText(
                context.text(
                        content.preload() ? "banks.preload.shortYes" : "banks.preload.shortNo"));
        BuildParticipation.show(build, context, content.included());
        edit.setDisable(!content.editable());
    }
}
