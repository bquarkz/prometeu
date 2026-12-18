package p.studio.core.assets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import p.studio.api.assets.AssetCapacityLevel;
import p.studio.api.assets.AssetFamily;

final class DefaultAssetCapacityPolicyTest {
    private final DefaultAssetCapacityPolicy policy = new DefaultAssetCapacityPolicy();

    @Test
    void derivesMaximumGlyphCountFromPixelBudgetAndMinimumSize() {
        assertEquals(4096, policy.maxArtifactsForGlyphBank(Map.of("tile_size", "8x8")));
        assertEquals(4096, policy.maxArtifactsForGlyphBank(Map.of("tile_size", "32x32")));
    }

    @Test
    void reportsExhaustedGlyphAndSoundBanks() {
        final var glyph =
                policy.evaluate(
                        AssetFamily.GLYPH_BANK, 64, Map.of("used_pixels", "262144"), Map.of(), 0);
        final var sound =
                policy.evaluate(
                        AssetFamily.SOUND_BANK,
                        2,
                        Map.of(),
                        Map.of(
                                "samples",
                                Map.of(
                                        "1", Map.of("offset", 0, "length", 600_000),
                                        "2", Map.of("offset", 600_000, "length", 600_000))),
                        0);

        assertTrue(glyph.blocked());
        assertEquals(AssetCapacityLevel.EXHAUSTED, glyph.level());
        assertTrue(sound.blocked());
        assertEquals("1200000 / 1048576 bytes", sound.labelText());
    }

    @Test
    void missingOrInvalidPixelMeasurementsAreUnavailable() {
        for (var metadata :
                List.of(
                        Map.<String, String>of(),
                        Map.of("used_pixels", "bad"),
                        Map.of("used_pixels", "-1"))) {
            var state = policy.evaluate(AssetFamily.GLYPH_BANK, 2, metadata, Map.of(), 0);
            assertEquals(-1, state.progress());
            assertEquals("Pixel capacity unavailable", state.labelText());
        }
        var over =
                policy.evaluate(
                        AssetFamily.GLYPH_BANK, 2, Map.of("used_pixels", "262208"), Map.of(), 0);
        assertEquals("262208 / 262144 pixels", over.labelText());
        assertTrue(over.blocked());
    }
}
