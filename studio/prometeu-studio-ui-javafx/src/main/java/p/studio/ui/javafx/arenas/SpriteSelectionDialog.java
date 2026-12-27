package p.studio.ui.javafx.arenas;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;
import javafx.stage.Window;
import p.studio.api.assets.AssetReference;
import p.studio.api.assets.GlyphBanks;
import p.studio.api.assets.metadata.AssetStudioGlyphSpecialization;
import p.studio.api.project.EditorScene.BehaviourReferenceTarget;
import p.studio.api.project.GameObjectDocument.BankOption;
import p.studio.ui.javafx.appearance.AppearanceContext;

/** A local draft: the caller receives a selection only when the user confirms. */
final class SpriteSelectionDialog {
    record Selection(BehaviourReferenceTarget tile, BehaviourReferenceTarget palette) {}

    private record Content(
            List<GlyphBanks.Entry> entries,
            Map<String, GlyphBanks.Tile> pixels,
            Map<String, GlyphBanks.Point> positions,
            Set<String> published,
            List<GlyphBanks.Palette> palettes,
            List<GlyphBanks.Palette> allPalettes) {}

    static Optional<Selection> show(
            Window owner,
            AppearanceContext context,
            Executor worker,
            Consumer<Throwable> report,
            GlyphBanks glyphBanks,
            List<BankOption> options,
            BehaviourReferenceTarget currentTile,
            BehaviourReferenceTarget currentPalette) {
        var dialog = new Dialog<Selection>();
        dialog.getDialogPane().setId("sprite-selection-dialog");
        var confirm = ButtonType.OK;
        dialog.getDialogPane().getButtonTypes().addAll(confirm, ButtonType.CANCEL);
        ArenaMenus.prepare(dialog, owner, context, "spriteChooseTitle", "spriteChooseConfirm");
        var accept = dialog.getDialogPane().lookupButton(confirm);
        accept.setDisable(true);
        var bank = new ComboBox<BankOption>();
        bank.setId("sprite-selection-bank");
        bank.setMaxWidth(Double.MAX_VALUE);
        bank.setDisable(true);
        bank.setPromptText(context.text("arenas.chooseBank"));
        var atlas = new SpriteAtlas(context);
        var paletteList = new FlowPane(6, 6);
        paletteList.setId("sprite-selection-palettes");
        var paletteScroll = new ScrollPane(paletteList);
        paletteScroll.setFitToWidth(true);
        paletteScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        paletteScroll.setPrefViewportWidth(220);
        paletteScroll.setMinWidth(180);
        var paletteCaption = new Label(context.text("arenas.spritePalettes"));
        paletteCaption.getStyleClass().add("arena-caption");
        var palettePanel = new VBox(6, paletteCaption, paletteScroll);
        VBox.setVgrow(paletteScroll, Priority.ALWAYS);
        palettePanel.setPrefWidth(240);
        var status = new Label(context.text("arenas.spriteChooseBankFirst"));
        status.setWrapText(true);
        status.getStyleClass().add("arena-caption");
        status.managedProperty().bind(status.visibleProperty());
        status.visibleProperty().bind(status.textProperty().isNotEmpty());
        var bankLabel = new Label(context.text("arenas.spriteBank"));
        bankLabel.getStyleClass().add("arena-caption");
        var toolbar = new HBox(8, bankLabel, bank);
        toolbar.getStyleClass().add("code-document-toolbar");
        toolbar.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(bank, Priority.ALWAYS);
        var workspace = new BorderPane(atlas);
        workspace.setRight(palettePanel);
        BorderPane.setMargin(palettePanel, new Insets(0, 0, 0, 10));
        var body = new VBox(8, toolbar, workspace, status);
        VBox.setVgrow(workspace, Priority.ALWAYS);
        body.setPadding(new Insets(12));
        body.setPrefSize(840, 620);
        dialog.getDialogPane().setContent(body);
        var revision = new long[1];
        var selection = new String[2];
        var content = new Content[1];
        atlas.onSelection(id -> {
            selection[0] = id;
            accept.setDisable(id == null || selection[1] == null);
        });
        var render = new Runnable[1];
        render[0] =
                () -> {
                    paletteList.getChildren().clear();
                    var data = content[0];
                    if (data == null) {
                        atlas.show(List.of(), Map.of(), Map.of(), Set.of(), null, null, List.of());
                        accept.setDisable(true);
                        return;
                    }
                    var chosenPalette =
                            data.palettes().stream()
                                    .filter(p -> p.id().equals(selection[1]))
                                    .findFirst()
                                    .orElse(null);
                    atlas.show(
                            data.entries(),
                            data.pixels(),
                            data.positions(),
                            data.published(),
                            selection[0],
                            chosenPalette,
                            data.allPalettes());
                    for (var palette : data.palettes()) {
                        var colors = new HBox(1);
                        for (long value : palette.colors()) {
                            var square =
                                    new Rectangle(
                                            9,
                                            18,
                                            Color.rgb(
                                                    (int) ((value >>> 24) & 255),
                                                    (int) ((value >>> 16) & 255),
                                                    (int) ((value >>> 8) & 255),
                                                    (value & 255) / 255.0));
                            square.setStroke(Color.GRAY);
                            colors.getChildren().add(square);
                        }
                        var button = new ToggleButton(palette.name(), colors);
                        button.setContentDisplay(ContentDisplay.TOP);
                        button.setWrapText(true);
                        button.setMaxWidth(218);
                        button.setId("sprite-selection-palette-" + palette.id());
                        button.setAccessibleText(palette.name());
                        button.setSelected(palette.id().equals(selection[1]));
                        button.setOnAction(event -> {
                            selection[1] = palette.id();
                            render[0].run();
                        });
                        paletteList.getChildren().add(button);
                    }
                    accept.setDisable(selection[0] == null || selection[1] == null);
                    status.setText(
                            data.published().isEmpty() || data.palettes().isEmpty()
                                    ? context.text("arenas.spriteChooseNoPublished")
                                    : "");
                };
        bank.valueProperty()
                .addListener((observable, before, selected) -> {
                    long request = ++revision[0];
                    content[0] = null;
                    selection[0] =
                            selected != null && selected.id().equals(currentTile.bankId())
                                    ? currentTile.memberId()
                                    : null;
                    selection[1] =
                            selected != null && selected.id().equals(currentPalette.bankId())
                                    ? currentPalette.memberId()
                                    : null;
                    render[0].run();
                    if (selected == null) {
                        status.setText(context.text("arenas.spriteChooseBankFirst"));
                        return;
                    }
                    status.setText(context.text("arenas.spriteChooseLoading"));
                    CompletableFuture.supplyAsync(() -> load(glyphBanks, selected), worker)
                            .whenCompleteAsync(
                                    (loaded, failure) -> {
                                        if (request != revision[0]
                                                || !dialog.isShowing()
                                                || context.isClosed()) return;
                                        if (failure != null) {
                                            status.setText(
                                                    context.text("arenas.spriteChooseLoadError"));
                                            report.accept(failure);
                                            return;
                                        }
                                        content[0] = loaded;
                                        if (!loaded.published().contains(selection[0]))
                                            selection[0] = null;
                                        if (loaded.palettes().stream()
                                                .noneMatch(palette ->
                                                        palette.id().equals(selection[1])))
                                            selection[1] = null;
                                        render[0].run();
                                    },
                                    Platform::runLater);
                });
        dialog.setOnShown(event -> {
            status.setText(context.text("arenas.spriteChooseLoadingBanks"));
            CompletableFuture.supplyAsync(() -> eligibleOptions(options, glyphBanks.list()), worker)
                    .whenCompleteAsync(
                            (eligible, failure) -> {
                                if (!dialog.isShowing() || context.isClosed()) return;
                                if (failure != null) {
                                    status.setText(context.text("arenas.spriteChooseLoadError"));
                                    report.accept(failure);
                                    return;
                                }
                                bank.getItems().setAll(eligible);
                                bank.setDisable(false);
                                if (eligible.isEmpty()) {
                                    status.setText(
                                            context.text("arenas.spriteChooseNoSpriteBanks"));
                                    return;
                                }
                                var selected =
                                        eligible.stream()
                                                .filter(b -> b.id().equals(currentTile.bankId()))
                                                .findFirst()
                                                .orElse(null);
                                if (selected == null)
                                    status.setText(context.text("arenas.spriteChooseBankFirst"));
                                else bank.setValue(selected);
                            },
                            Platform::runLater);
        });
        dialog.setOnHidden(event -> revision[0]++);
        dialog.setResultConverter(button ->
                button == confirm
                                && bank.getValue() != null
                                && selection[0] != null
                                && selection[1] != null
                        ? new Selection(
                                BehaviourReferenceTarget.member(bank.getValue().id(), selection[0]),
                                BehaviourReferenceTarget.member(bank.getValue().id(), selection[1]))
                        : null);
        try {
            return dialog.showAndWait();
        } finally {
            context.close();
        }
    }

    private static Content load(GlyphBanks banks, BankOption option) {
        var selected = findBank(banks, option);
        if (selected == null || selected.specialization() != AssetStudioGlyphSpecialization.SPRITES)
            return new Content(List.of(), Map.of(), Map.of(), Set.of(), List.of(), List.of());
        var ref = selected.reference();
        var tiles =
                option.members().stream()
                        .filter(m -> m.route().equals("tile"))
                        .map(m -> m.id())
                        .collect(Collectors.toSet());
        var palettes =
                option.members().stream()
                        .filter(m -> m.route().equals("palette"))
                        .map(m -> m.id())
                        .collect(Collectors.toSet());
        var entries = banks.entries(ref);
        var allPalettes = banks.paletteInventory(ref).palettes();
        var availablePalettes =
                allPalettes.stream().filter(p -> palettes.contains(p.id())).toList();
        return new Content(
                entries,
                banks.pixels(selected, entries, Runnable::run, () -> {}),
                banks.positionsPixels(ref, entries),
                tiles,
                availablePalettes,
                allPalettes);
    }

    static GlyphBanks.Bank findBank(GlyphBanks banks, BankOption option) {
        return findBank(banks.list(), option);
    }

    static List<BankOption> eligibleOptions(List<BankOption> options, List<GlyphBanks.Bank> banks) {
        return options.stream()
                .filter(option -> {
                    var bank = findBank(banks, option);
                    return bank != null
                            && bank.specialization() == AssetStudioGlyphSpecialization.SPRITES;
                })
                .toList();
    }

    private static GlyphBanks.Bank findBank(List<GlyphBanks.Bank> banks, BankOption option) {
        var uuid = AssetReference.forAssetUuid(option.id().toString());
        return banks.stream()
                .filter(bank -> {
                    if (bank.reference().equals(uuid)) return true;
                    var parent = bank.root().getParent();
                    while (parent != null
                            && (parent.getFileName() == null
                                    || !parent.getFileName().toString().equals("assets")))
                        parent = parent.getParent();
                    return parent != null && bank.address(parent).equals(option.address());
                })
                .findFirst()
                .orElse(null);
    }

    static WritableImage image(
            GlyphBanks.Tile tile,
            GlyphBanks.Palette selected,
            List<GlyphBanks.Palette> palettes,
            String entry) {
        int[] pixels = pixels(tile, selected, palettes, entry);
        var image = new WritableImage(tile.width(), tile.height());
        image.getPixelWriter()
                .setPixels(
                        0,
                        0,
                        tile.width(),
                        tile.height(),
                        PixelFormat.getIntArgbInstance(),
                        pixels,
                        0,
                        tile.width());
        return image;
    }

    static int[] pixels(
            GlyphBanks.Tile tile,
            GlyphBanks.Palette selected,
            List<GlyphBanks.Palette> palettes,
            String entry) {
        int[] pixels = tile.argb().clone();
        if (selected != null && !selected.original()) {
            var original =
                    palettes.stream()
                            .filter(p ->
                                    p.original()
                                            && Objects.equals(p.scheme(), selected.scheme())
                                            && p.artifacts().contains(entry))
                            .findFirst()
                            .orElse(null);
            if (original != null)
                for (int i = 0; i < pixels.length; i++)
                    for (int j = 0;
                            j < original.colors().size() && j < selected.colors().size();
                            j++)
                        if (pixels[i]
                                == Integer.rotateRight(original.colors().get(j).intValue(), 8)) {
                            pixels[i] = Integer.rotateRight(selected.colors().get(j).intValue(), 8);
                            break;
                        }
        }
        return pixels;
    }
}
