package p.studio.ui.javafx.assets;

import java.util.*;
import java.util.function.*;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import p.studio.api.assets.GlyphBanks;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.code.CodeIcon;
import p.studio.ui.javafx.components.PaletteColorPicker;
import p.studio.ui.javafx.components.PaletteSwatch;
import p.studio.ui.javafx.components.StudioIconButton;

/** Each group owns its tile selection and its palette variations. */
final class PaletteCards extends VBox {
    private final AppearanceContext context;
    private final Consumer<GlyphBanks.Palette> selectPalette,
            beginGroup,
            deleteGroup,
            deleteVariant;
    private final BiConsumer<GlyphBanks.Palette, Boolean> saveVariant;
    private final Runnable groupNameChanged;
    private final VBox originals = new VBox(8);
    private final StackPane bottom = new StackPane();
    private final Button addGroup = new Button();
    private final Label heading = new Label(), unassigned = new Label();
    private final VBox groupEditor = new VBox(8);
    private final TextField groupName = new TextField();
    private final Label groupStatus = new Label();
    private final FlowPane groupColors = new FlowPane(3, 3);
    private final Button groupOk = new Button(), groupCancel = new Button();
    private final ProgressIndicator pending = new ProgressIndicator();
    private boolean editingGroup, fixedName;
    private static final int CARDS_PER_PAGE = 32;
    private GlyphBanks.PaletteInventory inventory;
    private final Label totals = new Label();
    private int pageIndex;
    private GlyphBanks.Bank bank;
    private List<GlyphBanks.Palette> palettes = List.of();
    private List<GlyphBanks.Entry> entries = List.of();
    private GlyphBanks.Palette selected;
    private boolean locked;

    PaletteCards(
            AppearanceContext context,
            Consumer<GlyphBanks.Palette> selectPalette,
            Consumer<GlyphBanks.Palette> beginGroup,
            Consumer<GlyphBanks.Palette> deleteGroup,
            Consumer<GlyphBanks.Palette> deleteVariant,
            BiConsumer<GlyphBanks.Palette, Boolean> saveVariant,
            Runnable groupNameChanged,
            Runnable confirmGroup,
            Runnable cancelGroup) {
        super(12);
        this.context = context;
        this.selectPalette = selectPalette;
        this.beginGroup = beginGroup;
        this.deleteGroup = deleteGroup;
        this.deleteVariant = deleteVariant;
        this.saveVariant = saveVariant;
        this.groupNameChanged = groupNameChanged;
        setId("bank-palette-pane");
        setPadding(new Insets(10));
        setMinWidth(180);
        setPrefWidth(300);
        context.observe(() -> {
            heading.setText(context.text("banks.groups"));
            addGroup.setText(context.text("banks.groupAddAction"));
        });
        heading.getStyleClass().add("studio-title");
        heading.setId("palette-heading");
        originals.setId("palette-originals");
        addGroup.setId("palette-group-add");
        StudioIconButton.configure(addGroup, CodeIcon.ADD, context, "banks.groupAdd");
        addGroup.getStyleClass().add("bank-group-add");
        addGroup.setMaxWidth(Double.MAX_VALUE);
        addGroup.setPrefHeight(46);
        addGroup.setOnAction(e -> beginGroup.accept(null));
        groupName.setId("palette-group-name");
        groupName.getStyleClass().add("studio-field");
        groupName.textProperty().addListener((o, a, b) -> groupNameChanged.run());
        groupOk.setId("palette-group-ok");
        groupCancel.setId("palette-group-cancel");
        StudioIconButton.configure(groupOk, CodeIcon.CHECK, context, "banks.groupOk");
        StudioIconButton.configure(groupCancel, CodeIcon.CLOSE_TAB, context, "banks.cancelAtlas");
        groupOk.setOnAction(e -> confirmGroup.run());
        groupCancel.setOnAction(e -> cancelGroup.run());
        groupStatus.setId("palette-group-status");
        groupStatus.setWrapText(true);
        groupEditor.setId("palette-group-editor");
        var formActions = new HBox(6, groupCancel, groupOk);
        formActions.setAlignment(Pos.CENTER_RIGHT);
        groupEditor.getChildren().addAll(groupName, formActions, groupStatus, groupColors);
        pending.setId("palette-pending");
        pending.setPrefSize(18, 18);
        pending.setMaxSize(18, 18);
        pending.setVisible(false);
        pending.setManaged(false);
        totals.setId("palette-build-count");
        totals.setWrapText(true);
        getChildren().addAll(new HBox(10, heading, pending), totals, unassigned, originals, bottom);
        render();
    }

    void show(
            GlyphBanks.Bank bank,
            List<GlyphBanks.Palette> values,
            List<GlyphBanks.Entry> entries,
            GlyphBanks.PaletteInventory inventory,
            boolean locked,
            String selectedId) {
        if (this.bank != bank) pageIndex = 0;
        if (this.bank == bank
                && palettes == values
                && this.inventory == inventory
                && this.locked == locked
                && this.entries.equals(entries)
                && Objects.equals(selectedId, selected == null ? null : selected.id())) return;
        this.bank = bank;
        this.palettes = List.copyOf(values);
        this.entries = List.copyOf(entries);
        this.inventory = inventory;
        this.locked = locked;
        selected =
                palettes.stream().filter(p -> p.id().equals(selectedId)).findFirst().orElse(null);
        render();
    }

    void beginEditing(GlyphBanks.Palette group) {
        editingGroup = true;
        fixedName = group != null;
        groupName.setText(group == null ? nextGroup() : group.scheme());
        groupName.setDisable(fixedName);
        render();
    }

    void restoreEditing(GlyphBanks.Palette group, String name) {
        beginEditing(group);
        groupName.setText(name);
    }

    void endEditing() {
        editingGroup = false;
        render();
    }

    void selectGroup(String name) {
        selected =
                palettes.stream()
                        .filter(p -> p.original() && p.scheme().equals(name))
                        .findFirst()
                        .orElse(null);
        render();
        selectPalette.accept(selected);
    }

    String editingName() {
        return groupName.getText().strip();
    }

    String editingText() {
        return groupName.getText();
    }

    void groupActions(boolean valid, boolean busy) {
        groupOk.setDisable(!valid || busy);
        groupCancel.setDisable(busy);
        groupName.setDisable(busy || fixedName);
    }

    void setPending(boolean value) {
        pending.setManaged(value);
        pending.setVisible(value);
    }

    void previewGroup(int tiles, Set<Integer> colors) {
        groupStatus.setText(context.text("banks.groupSelection", tiles, colors.size()));
        groupColors.getChildren().clear();
        int shown = 0;
        for (int argb : colors) {
            if (shown++ == 24) break;
            groupColors.getChildren().add(new PaletteSwatch(PaletteSwatch.argb(argb), 20));
        }
    }

    private void render() {
        if (groupEditor.getParent() instanceof Pane parent)
            parent.getChildren().remove(groupEditor);
        originals.getChildren().clear();
        var variants = new LinkedHashMap<String, List<GlyphBanks.Palette>>();
        var includedVariants = new HashMap<String, Integer>();
        int published = inventory == null ? 0 : inventory.unlistedPublished();
        for (var palette : palettes) {
            if (palette.published()) published++;
            if (!palette.original()) {
                variants.computeIfAbsent(palette.scheme(), ignored -> new ArrayList<>())
                        .add(palette);
                if (palette.published()) includedVariants.merge(palette.scheme(), 1, Integer::sum);
            }
        }
        totals.setText(
                context.text(
                        "banks.paletteInventory",
                        palettes.size(),
                        published,
                        GlyphBanks.PaletteInventory.CAPACITY));
        var ordered = new ArrayList<GlyphBanks.Palette>(palettes.size());
        for (var original : palettes)
            if (original.original()) {
                ordered.add(original);
                ordered.addAll(variants.getOrDefault(original.scheme(), List.of()));
            }
        int pages = Math.ceilDiv(ordered.size(), CARDS_PER_PAGE);
        if (pages <= 1) {
            pageIndex = 0;
            fillPage(originals, ordered, variants, includedVariants);
        } else {
            var navigation = new Pagination(pages, Math.min(pageIndex, pages - 1));
            navigation.setMaxPageIndicatorCount(5);
            navigation.setPageFactory(page -> {
                var content = new VBox(8);
                int start = page * CARDS_PER_PAGE;
                fillPage(
                        content,
                        ordered.subList(start, Math.min(start + CARDS_PER_PAGE, ordered.size())),
                        variants,
                        includedVariants);
                return content;
            });
            navigation
                    .currentPageIndexProperty()
                    .addListener((o, old, page) -> pageIndex = page.intValue());
            originals.getChildren().add(navigation);
        }
        var assigned = new HashSet<String>();
        palettes.stream()
                .filter(GlyphBanks.Palette::original)
                .forEach(p -> assigned.addAll(p.artifacts()));
        int free = (int) entries.stream().filter(e -> !assigned.contains(e.id())).count();
        unassigned.setText(context.text("banks.groupUnassigned", free));
        addGroup.setDisable(editingGroup || locked || bank == null || entries.isEmpty());
        bottom.getChildren().setAll(editingGroup && !fixedName ? groupEditor : addGroup);
    }

    private void fillPage(
            VBox container,
            List<GlyphBanks.Palette> rows,
            Map<String, List<GlyphBanks.Palette>> variants,
            Map<String, Integer> includedVariants) {
        VBox group = null;
        for (var row : rows) {
            if (row.original() || group == null) {
                group = new VBox(6);
                container.getChildren().add(group);
                if (!row.original()) group.getChildren().add(new Label(row.scheme()));
            }
            var item =
                    card(
                            row,
                            variants.getOrDefault(row.scheme(), List.of()).size(),
                            includedVariants.getOrDefault(row.scheme(), 0));
            if (!row.original()) VBox.setMargin(item, new Insets(0, 0, 0, 18));
            group.getChildren().add(item);
        }
    }

    private Button action(
            CodeIcon icon, String id, String tooltip, boolean disabled, Runnable handler) {
        var button = new Button();
        button.setId(id);
        StudioIconButton.configure(button, icon, context, tooltip);
        button.setDisable(disabled);
        button.setOnAction(e -> {
            handler.run();
            e.consume();
        });
        return button;
    }

    private VBox card(GlyphBanks.Palette palette, int variantCount, int includedVariants) {
        var colors = new FlowPane(3, 3);
        for (long rgba : palette.colors())
            colors.getChildren().add(new PaletteSwatch(color(rgba), 20));
        var title =
                new Label(
                        palette.original()
                                ? palette.scheme() + " · " + palette.artifacts().size() + " tiles"
                                : palette.name());
        title.setWrapText(true);
        title.setMinWidth(0);
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        var actions = new HBox(4);
        actions.setAlignment(Pos.CENTER_RIGHT);
        if (palette.original()) {
            boolean hasVariants = variantCount > 0;
            actions.getChildren()
                    .addAll(
                            action(
                                    CodeIcon.ADD,
                                    "palette-add",
                                    "banks.createVariation",
                                    editingGroup || locked,
                                    () -> create(palette)),
                            action(
                                    CodeIcon.EDIT,
                                    "palette-group-edit",
                                    "banks.groupEdit",
                                    editingGroup || locked,
                                    () -> {
                                        selected = palette;
                                        beginGroup.accept(palette);
                                    }),
                            action(
                                    CodeIcon.DELETE,
                                    "palette-group-remove",
                                    hasVariants ? "banks.groupHasVariants" : "banks.groupRemove",
                                    editingGroup || locked || hasVariants,
                                    () -> removeGroup(palette)));
        } else
            actions.getChildren()
                    .addAll(
                            action(
                                    CodeIcon.EDIT,
                                    "palette-edit",
                                    "banks.editVariation",
                                    editingGroup || locked,
                                    () -> edit(palette)),
                            action(
                                    CodeIcon.DELETE,
                                    "palette-variant-remove",
                                    "banks.deleteVariation",
                                    editingGroup || locked,
                                    () -> removeVariant(palette)));
        var chip = new Label();
        chip.getStyleClass().add("bank-tree-chip");
        chip.setMinWidth(Label.USE_PREF_SIZE);
        BuildParticipation.show(chip, context, palette.published());
        chip.setTooltip(
                new Tooltip(
                        context.text(
                                palette.published()
                                        ? "banks.build.included"
                                        : "banks.build.excluded")));
        var row = new HBox(6, title, chip, actions);
        row.setAlignment(Pos.CENTER_LEFT);
        var card = new VBox(5, row, colors);
        card.setUserData(palette.id());
        card.setPadding(new Insets(8));
        card.setStyle(
                "-fx-border-color: "
                        + (selected != null && selected.id().equals(palette.id())
                                ? "-studio-accent"
                                : "-studio-border")
                        + "; -fx-background-color: -studio-surface;");
        if (palette.original() && variantCount > 0)
            card.getChildren()
                    .add(
                            new Label(
                                    context.text(
                                            "banks.groupBuildVariants",
                                            includedVariants,
                                            variantCount)));
        if (editingGroup
                && fixedName
                && palette.original()
                && palette.scheme().equals(groupName.getText()))
            card.getChildren().add(groupEditor);
        card.setOnMouseClicked(e -> {
            if (!editingGroup) {
                selected = palette;
                render();
                selectPalette.accept(palette);
            }
            e.consume();
        });
        return card;
    }

    private String nextGroup() {
        int n = 1;
        var ids = new HashSet<String>();
        palettes.stream().filter(GlyphBanks.Palette::original).forEach(p -> ids.add(p.scheme()));
        while (ids.contains("group-" + n)) n++;
        return "group-" + n;
    }

    private void removeGroup(GlyphBanks.Palette original) {
        if (confirm("banks.groupRemoveConfirm", original.scheme(), "palette-delete-confirm"))
            deleteGroup.accept(original);
    }

    private void removeVariant(GlyphBanks.Palette variant) {
        if (confirm(
                "banks.variationRemoveConfirm", variant.name(), "palette-variant-delete-confirm"))
            deleteVariant.accept(variant);
    }

    private boolean confirm(String key, String name, String id) {
        var dialog =
                new Alert(
                        Alert.AlertType.CONFIRMATION,
                        context.text(key, name),
                        ButtonType.OK,
                        ButtonType.CANCEL);
        dialog.getDialogPane().setId(id);
        dialog.initOwner(getScene().getWindow());
        var child = context.child();
        child.attach(dialog.getDialogPane());
        try {
            return dialog.showAndWait().filter(ButtonType.OK::equals).isPresent();
        } finally {
            child.close();
        }
    }

    private void create(GlyphBanks.Palette original) {
        var dialog = new TextInputDialog();
        dialog.getDialogPane().setId("palette-variant-create-dialog");
        dialog.initOwner(getScene().getWindow());
        dialog.setHeaderText(context.text("banks.variationName"));
        var child = context.child();
        child.attach(dialog.getDialogPane());
        Optional<String> name;
        try {
            name = dialog.showAndWait();
        } finally {
            child.close();
        }
        name.filter(v -> !v.isBlank())
                .ifPresent(value ->
                        saveVariant.accept(
                                new GlyphBanks.Palette(
                                        UUID.randomUUID().toString(),
                                        value,
                                        original.colors(),
                                        false,
                                        false,
                                        original.scheme(),
                                        original.artifacts()),
                                true));
    }

    private void edit(GlyphBanks.Palette palette) {
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(getScene().getWindow());
        dialog.setTitle(context.text("banks.editVariation"));
        var pane = dialog.getDialogPane();
        pane.setId("palette-variant-edit-dialog");
        var child = context.child();
        child.attach(pane);
        var ok = new ButtonType(child.text("banks.saveAtlas"), ButtonBar.ButtonData.OK_DONE);
        var cancel =
                new ButtonType(child.text("banks.cancelAtlas"), ButtonBar.ButtonData.CANCEL_CLOSE);
        pane.getButtonTypes().addAll(ok, cancel);
        pane.lookupButton(ok).getStyleClass().addAll("studio-button", "primary");
        pane.lookupButton(cancel).getStyleClass().add("studio-button");

        var name = new TextField(palette.name());
        name.setId("palette-variant-name");
        name.getStyleClass().add("studio-field");
        var published = new CheckBox(child.text("banks.publishVariation"));
        published.setSelected(palette.published());
        BuildParticipation.follow(published);
        int other = inventory == null ? 0 : inventory.unlistedPublished();
        if (!palette.published()
                && other + palettes.stream().filter(GlyphBanks.Palette::published).count()
                        >= GlyphBanks.PaletteInventory.CAPACITY) {
            published.setDisable(true);
            published.setTooltip(new Tooltip(child.text("banks.paletteBuildFull")));
        }
        var colors = new FlowPane(4, 4);
        colors.setId("palette-variant-colors");
        colors.setPrefWrapLength(Math.max(1, palette.colors().size() * 32 - 4));
        var pickers = new ArrayList<PaletteColorPicker>();
        for (long value : palette.colors()) {
            var picker = new PaletteColorPicker(color(value), child);
            String position = child.text("banks.colorPosition", pickers.size());
            picker.setAccessibleText(position);
            picker.setTooltip(new Tooltip(position));
            pickers.add(picker);
            colors.getChildren().add(picker);
        }
        pane.setContent(new VBox(10, name, colors, published));
        boolean accepted;
        try {
            accepted = dialog.showAndWait().filter(ok::equals).isPresent();
        } finally {
            child.close();
        }
        if (accepted)
            saveVariant.accept(
                    new GlyphBanks.Palette(
                            palette.id(),
                            name.getText(),
                            pickers.stream().map(p -> rgba(p.getValue())).toList(),
                            false,
                            published.isSelected(),
                            palette.scheme(),
                            palette.artifacts()),
                    false);
    }

    private static Color color(long c) {
        return Color.rgb(
                (int) (c >>> 24 & 255),
                (int) (c >>> 16 & 255),
                (int) (c >>> 8 & 255),
                (c & 255) / 255.0);
    }

    private static long rgba(Color c) {
        return ((long) Math.round(c.getRed() * 255) << 24)
                | ((long) Math.round(c.getGreen() * 255) << 16)
                | ((long) Math.round(c.getBlue() * 255) << 8)
                | Math.round(c.getOpacity() * 255);
    }
}
