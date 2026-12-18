package p.studio.core.assets.animation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import p.animation.AnimationTimeline;
import p.animation.GlyphBankLayout;

class AnimationPreviewRendererTest {
    @Test
    void rendersGlyphOverTransparentFramebuffer() throws Exception {
        byte[] palette = new byte[96];
        byte[] colors = {
            10, 20, 30, 0, (byte) 255, (byte) 255, (byte) 255, (byte) 128, 40, 50, 60, (byte) 255
        };
        System.arraycopy(colors, 0, palette, 0, colors.length);
        var glyph = new GlyphBankLayout.Glyph("glyph", 0, "hash", null, 3, 1, new byte[] {0, 1, 2});
        var bank =
                new GlyphBankLayout(UUID.randomUUID(), "revision", null, List.of(glyph), palette);
        var frame =
                new AnimationTimeline.Observation(
                        "clip", "glyph", 0, 0, AnimationTimeline.State.Playing);
        var capture = new AnimationPreviewRenderer().render(bank, frame, 0, "revision");
        var image = ImageIO.read(new ByteArrayInputStream(capture.png()));
        assertEquals(0, image.getRGB(0, 0));
        assertEquals(0x80ffffff, image.getRGB(1, 0));
        assertEquals(0xff28323c, image.getRGB(2, 0));
    }

    @Test
    void rendersLastPaletteEntryAndRejectsOutOfRangeIndex() throws Exception {
        byte[] palette = new byte[192];
        int offset = 96 + 23 * 4;
        palette[offset] = 17;
        palette[offset + 1] = 34;
        palette[offset + 2] = 51;
        palette[offset + 3] = (byte) 255;
        var glyph = new GlyphBankLayout.Glyph("glyph", 0, "hash", null, 1, 1, new byte[] {23});
        var bank =
                new GlyphBankLayout(UUID.randomUUID(), "revision", null, List.of(glyph), palette);
        var frame =
                new AnimationTimeline.Observation(
                        "clip", "glyph", 0, 0, AnimationTimeline.State.Playing);
        var image =
                ImageIO.read(
                        new ByteArrayInputStream(
                                new AnimationPreviewRenderer()
                                        .render(bank, frame, 1, "revision")
                                        .png()));
        assertEquals(0xff112233, image.getRGB(0, 0));
        var bad = new GlyphBankLayout.Glyph("glyph", 0, "hash", null, 1, 1, new byte[] {24});
        var invalid =
                new GlyphBankLayout(bank.assetUuid(), "revision", null, List.of(bad), palette);
        assertThrows(
                IllegalArgumentException.class,
                () -> new AnimationPreviewRenderer().render(invalid, frame, 1, "revision"));
    }
}
