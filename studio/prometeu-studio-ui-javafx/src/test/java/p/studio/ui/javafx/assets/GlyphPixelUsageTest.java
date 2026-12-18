package p.studio.ui.javafx.assets;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.GlyphBanks;

final class GlyphPixelUsageTest {
    private static GlyphBanks.Entry entry(String id) {
        return new GlyphBanks.Entry(id, 0, "", "", "", "");
    }

    @Test
    void sumsActualDimensionsIncludingMixedSizes() {
        var entries = List.of(entry("large"), entry("small"));
        var pixels =
                Map.of(
                        "large",
                        new GlyphBanks.Tile(512, 512, new int[0]),
                        "small",
                        new GlyphBanks.Tile(8, 8, new int[0]));
        assertEquals(262208, GlyphPixelUsage.measure(entries, pixels).orElseThrow());
        assertEquals(0, GlyphPixelUsage.measure(List.of(), Map.of()).orElseThrow());
    }

    @Test
    void missingOrInvalidDimensionsMakeTheWholeMeasurementUnavailable() {
        var entries = List.of(entry("known"), entry("missing"));
        var pixels = Map.of("known", new GlyphBanks.Tile(8, 8, new int[0]));
        assertTrue(GlyphPixelUsage.measure(entries, pixels).isEmpty());
        assertTrue(GlyphPixelUsage.measure(List.of(entry("known")), Map.of()).isEmpty());
        assertTrue(
                GlyphPixelUsage.measure(
                                List.of(entry("known")),
                                Map.of("known", new GlyphBanks.Tile(0, 8, new int[0])))
                        .isEmpty());
    }
}
