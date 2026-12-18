package p.studio.ui.javafx.assets;

import java.util.*;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import p.studio.api.assets.GlyphBanks.Tile;

/** Index source pixels by the group's original palette, then render a selected variation. */
final class AtlasPalettePreview {
    private record IndexKey(Tile tile, List<Long> base) {}

    private record Indexed(Tile tile, int[] indices) {}

    private record RenderKey(Indexed indexed, List<Long> colors) {}

    private static <K, V> Map<K, V> cache() {
        return new LinkedHashMap<>(128, .75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> entry) {
                return size() > 2048;
            }
        };
    }

    private final Map<IndexKey, Indexed> indexed = cache();
    private final Map<RenderKey, Image> rendered = cache();

    Image render(Tile tile, List<Long> base, List<Long> colors) {
        var indexKey = new IndexKey(tile, base);
        var indices =
                indexed.computeIfAbsent(
                        indexKey,
                        key -> {
                            var byColor = new HashMap<Integer, Integer>();
                            for (int i = 0; i < base.size(); i++)
                                byColor.putIfAbsent(toArgb(base.get(i)), i);
                            var values = new int[tile.argb().length];
                            for (int i = 0; i < values.length; i++)
                                values[i] = byColor.getOrDefault(tile.argb()[i], -1);
                            return new Indexed(tile, values);
                        });
        return rendered.computeIfAbsent(
                new RenderKey(indices, colors),
                key -> {
                    var pixels = tile.argb().clone();
                    for (int i = 0; i < pixels.length; i++) {
                        int index = indices.indices[i];
                        if (index >= 0 && index < colors.size())
                            pixels[i] = toArgb(colors.get(index));
                    }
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
                });
    }

    private static int toArgb(long rgba) {
        return Integer.rotateRight((int) rgba, 8);
    }
}
