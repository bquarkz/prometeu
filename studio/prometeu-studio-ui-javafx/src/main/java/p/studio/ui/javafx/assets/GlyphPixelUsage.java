package p.studio.ui.javafx.assets;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import p.studio.api.assets.GlyphBanks;

/** Pixel usage is known only when every included image has valid dimensions. */
final class GlyphPixelUsage {
    private GlyphPixelUsage() {}

    static OptionalLong measure(
            List<GlyphBanks.Entry> entries, Map<String, GlyphBanks.Tile> pixels) {
        long used = 0;
        for (var entry : entries) {
            var tile = pixels.get(entry.id());
            if (tile == null || tile.width() <= 0 || tile.height() <= 0)
                return OptionalLong.empty();
            try {
                used = Math.addExact(used, (long) tile.width() * tile.height());
            } catch (ArithmeticException overflow) {
                return OptionalLong.empty();
            }
        }
        return OptionalLong.of(used);
    }
}
