package p.studio.core.assets.animation;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import p.animation.*;
import p.studio.api.automation.CanonicalCapture;

/** Toolkit-neutral rendering consumes the exact Packer material indices/palette bytes. */
public final class AnimationPreviewRenderer {
    public CanonicalCapture render(
            GlyphBankLayout bank,
            AnimationTimeline.Observation frame,
            int paletteId,
            String revision) {
        byte[] palettes = bank.rgbaPalettes();
        if (paletteId < 0 || paletteId >= palettes.length / 96)
            throw new IllegalArgumentException("invalid_palette");
        var glyph =
                bank.glyphs().stream()
                        .filter(g ->
                                g.glyphId() == frame.glyphId()
                                        && g.artifactId().equals(frame.artifactId()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("unknown_glyph"));
        byte[] indices = glyph.indices();
        if (glyph.width() <= 0
                || glyph.height() <= 0
                || indices.length != glyph.width() * glyph.height())
            throw new IllegalArgumentException("invalid_glyph_pixels");
        var image = new BufferedImage(glyph.width(), glyph.height(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < glyph.height(); y++)
            for (int x = 0; x < glyph.width(); x++) {
                int index = Byte.toUnsignedInt(indices[y * glyph.width() + x]);
                if (index >= 24) throw new IllegalArgumentException("invalid_material_index");
                int offset = paletteId * 96 + index * 4;
                int rgba =
                        (Byte.toUnsignedInt(palettes[offset]) << 24)
                                | (Byte.toUnsignedInt(palettes[offset + 1]) << 16)
                                | (Byte.toUnsignedInt(palettes[offset + 2]) << 8)
                                | Byte.toUnsignedInt(palettes[offset + 3]);
                // A transparent source leaves the initially transparent framebuffer untouched.
                // A partial source over transparent retains its unpremultiplied RGBA values.
                if ((rgba & 255) != 0) image.setRGB(x, y, (rgba >>> 8) | ((rgba & 255) << 24));
            }
        try (var out = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, "png", out))
                throw new IllegalStateException("PNG encoder unavailable");
            return new CanonicalCapture(
                    "animation:" + bank.assetUuid(),
                    revision,
                    frame.phase(),
                    frame.phase(),
                    glyph.width(),
                    glyph.height(),
                    glyph.width(),
                    out.toByteArray());
        } catch (IOException error) {
            throw new IllegalStateException("Preview encoding failed", error);
        }
    }
}
