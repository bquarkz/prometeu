package p.studio.ui.javafx.assets;

import java.util.*;
import java.util.function.*;
import javafx.scene.control.*;
import javafx.scene.image.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import p.studio.api.assets.GlyphBanks;
import p.studio.ui.javafx.appearance.AppearanceContext;
import p.studio.ui.javafx.components.PaletteSwatch;

/** Color positions are explained on the art; preview is local, publication is explicit. */
final class BankPalettePane extends VBox {
    private final AppearanceContext context;
    private final GlyphBanks banks;
    private final BiConsumer<Supplier<Boolean>, Runnable> submit;
    private final ComboBox<GlyphBanks.Palette> variants = new ComboBox<>();
    private final FlowPane swatches = new FlowPane(5, 5), art = new FlowPane(12, 12);
    private final CheckBox published = new CheckBox();
    private final ColorPicker color = new ColorPicker();
    private final Label caption = new Label();
    private GlyphBanks.Bank bank;
    private List<GlyphBanks.Entry> entries = List.of();
    private List<GlyphBanks.Palette> palettes = List.of();
    private int index = -1;
    private boolean filling;

    BankPalettePane(
            AppearanceContext context,
            GlyphBanks banks,
            BiConsumer<Supplier<Boolean>, Runnable> submit) {
        super(10);
        this.context = context;
        this.banks = banks;
        this.submit = submit;
        setId("bank-palette-pane");
        swatches.setId("bank-palette-swatches");
        variants.setId("bank-preview-palette");
        published.setId("bank-publish-palette");
        BuildParticipation.follow(published);
        color.setId("bank-palette-color");
        var create = new Button();
        context.observe(() -> {
            create.setText(context.text("banks.createVariation"));
            published.setText(context.text("banks.publishVariation"));
        });
        create.setOnAction(e -> {
            if (bank == null || palettes.isEmpty()) return;
            var name = new TextInputDialog();
            name.initOwner(getScene().getWindow());
            name.setHeaderText(context.text("banks.variationName"));
            name.showAndWait()
                    .ifPresent(value -> {
                        String id = UUID.randomUUID().toString();
                        var current =
                                variants.getValue() == null
                                        ? palettes.getFirst()
                                        : variants.getValue();
                        var colors = current.colors();
                        submit.accept(
                                () -> {
                                    banks.savePalette(
                                            bank.reference(),
                                            id,
                                            value,
                                            colors,
                                            false,
                                            current.scheme());
                                    return true;
                                },
                                () -> reload(id));
                    });
        });
        variants.setOnAction(e -> {
            if (!filling) {
                index = -1;
                render();
            }
        });
        published.setOnAction(e -> {
            var palette = variants.getValue();
            if (!filling && palette != null && !palette.original())
                save(palette, palette.colors(), published.isSelected());
        });
        color.setOnAction(e -> {
            var palette = variants.getValue();
            if (filling || palette == null || palette.original() || index < 0) return;
            var colors = new ArrayList<>(palette.colors());
            var value = color.getValue();
            long rgba =
                    ((long) Math.round(value.getRed() * 255) << 24)
                            | ((long) Math.round(value.getGreen() * 255) << 16)
                            | ((long) Math.round(value.getBlue() * 255) << 8)
                            | Math.round(value.getOpacity() * 255);
            colors.set(index, rgba);
            save(palette, colors, palette.published());
        });
        setMinWidth(0);
        variants.setMaxWidth(Double.MAX_VALUE);
        create.setWrapText(true);
        published.setWrapText(true);
        caption.setWrapText(true);
        art.setPrefWrapLength(340);
        getChildren()
                .addAll(
                        new VBox(8, variants, create),
                        published,
                        swatches,
                        new VBox(8, color, caption),
                        art);
    }

    void show(
            GlyphBanks.Bank bank,
            List<GlyphBanks.Entry> entries,
            List<GlyphBanks.Palette> palettes) {
        String selected = variants.getValue() == null ? null : variants.getValue().id();
        this.bank = bank;
        this.entries = List.copyOf(entries);
        this.palettes = List.copyOf(palettes);
        filling = true;
        variants.getItems().setAll(palettes);
        variants.setValue(
                palettes.stream()
                        .filter(p -> p.id().equals(selected))
                        .findFirst()
                        .orElse(palettes.isEmpty() ? null : palettes.getFirst()));
        filling = false;
        render();
    }

    private void reload(String id) {
        submit.accept(
                () -> {
                    palettes = banks.palettes(bank.reference());
                    return true;
                },
                () -> {
                    filling = true;
                    variants.getItems().setAll(palettes);
                    variants.setValue(
                            palettes.stream()
                                    .filter(p -> p.id().equals(id))
                                    .findFirst()
                                    .orElse(null));
                    filling = false;
                    render();
                });
    }

    private void save(GlyphBanks.Palette palette, List<Long> colors, boolean include) {
        submit.accept(
                () -> {
                    banks.savePalette(
                            bank.reference(),
                            palette.id(),
                            palette.name(),
                            colors,
                            include,
                            palette.scheme());
                    return true;
                },
                () -> reload(palette.id()));
    }

    private void render() {
        var palette = variants.getValue();
        swatches.getChildren().clear();
        art.getChildren().clear();
        if (palette == null || palettes.isEmpty()) return;
        filling = true;
        published.setSelected(palette.published());
        published.setDisable(palette.original());
        color.setDisable(palette.original() || index < 0);
        filling = false;
        var original =
                palettes.stream()
                        .filter(p -> p.original() && p.scheme().equals(palette.scheme()))
                        .findFirst()
                        .orElseThrow()
                        .colors();
        for (int i = 0; i < palette.colors().size(); i++) {
            final int selected = i;
            long rgba = palette.colors().get(i);
            var chip = new Button(Integer.toString(i));
            chip.setAccessibleText(context.text("banks.colorPosition", i));
            chip.setGraphic(new PaletteSwatch(rgba(rgba), 24));
            chip.setOnAction(e -> {
                index = selected;
                filling = true;
                color.setValue(rgba(palette.colors().get(index)));
                filling = false;
                render();
            });
            swatches.getChildren().add(chip);
        }
        int affected = 0;
        for (var entry : entries) {
            if (!palette.artifacts().contains(entry.id())) continue;
            var source = new Image(bank.root().resolve(entry.path()).toUri().toString(), false);
            if (source.isError()) continue;
            var image = new WritableImage((int) source.getWidth(), (int) source.getHeight());
            boolean uses = false;
            for (int y = 0; y < source.getHeight(); y++)
                for (int x = 0; x < source.getWidth(); x++) {
                    int argb = source.getPixelReader().getArgb(x, y);
                    long rgba = Integer.toUnsignedLong((argb << 8) | ((argb >>> 24) & 255));
                    int position = original.indexOf(rgba);
                    Color value =
                            position < 0 || position >= palette.colors().size()
                                    ? source.getPixelReader().getColor(x, y)
                                    : rgba(palette.colors().get(position));
                    if (index >= 0) {
                        if (position == index) uses = true;
                        else
                            value =
                                    new Color(
                                            value.getRed(),
                                            value.getGreen(),
                                            value.getBlue(),
                                            value.getOpacity() * .2);
                    }
                    image.getPixelWriter().setColor(x, y, value);
                }
            if (uses) affected++;
            var view = new ImageView(image);
            view.setFitWidth(80);
            view.setFitHeight(80);
            view.setPreserveRatio(true);
            view.setSmooth(false);
            var label = new Label(entry.label());
            label.setWrapText(true);
            var tile = new VBox(5, view, label);
            tile.setPrefWidth(140);
            art.getChildren().add(tile);
        }
        caption.setText(
                context.text(index < 0 ? "banks.colorHint" : "banks.colorImpact", index, affected));
    }

    private static Color rgba(long value) {
        return Color.rgb(
                (int) ((value >>> 24) & 255),
                (int) ((value >>> 16) & 255),
                (int) ((value >>> 8) & 255),
                (value & 255) / 255.0);
    }
}
