package p.studio.app.evidence;

import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;
import p.studio.api.automation.*;

/** PNG sample expansion only: no resize, gamma, perceptual or color-profile transform. */
public final class PngEvidenceCodec implements EvidenceStore.Codec {
    public Evidence.Pixels decode(byte[] png) {
        try {
            if (png.length < 33
                    || png.length > 32 * 1024 * 1024
                    || png[0] != (byte) 137
                    || png[1] != 80
                    || png[2] != 78
                    || png[3] != 71)
                throw new IllegalArgumentException("Expected bounded PNG bytes");
            int depth = Byte.toUnsignedInt(png[24]), type = Byte.toUnsignedInt(png[25]);
            if (depth != 8 && !(type == 3 && (depth == 1 || depth == 2 || depth == 4)))
                throw new IllegalArgumentException("PNG must expand losslessly to RGBA8");
            try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(png))) {
                var readers = ImageIO.getImageReaders(in);
                if (!readers.hasNext()) throw new IllegalArgumentException("Unsupported PNG");
                var reader = readers.next();
                try {
                    reader.setInput(in, true, true);
                    int w = reader.getWidth(0), h = reader.getHeight(0);
                    if (w <= 0 || h <= 0 || (long) w * h > 16_777_216)
                        throw new IllegalArgumentException("Image exceeds pixel bound");
                    var image = reader.read(0);
                    var raster = image.getRaster();
                    var model = image.getColorModel();
                    var rgba = new byte[Math.multiplyExact(Math.multiplyExact(w, h), 4)];
                    for (int y = 0; y < h; y++)
                        for (int x = 0; x < w; x++) {
                            int at = (y * w + x) * 4;
                            if (type == 3) {
                                int argb = model.getRGB(raster.getDataElements(x, y, null));
                                rgba[at] = (byte) (argb >>> 16);
                                rgba[at + 1] = (byte) (argb >>> 8);
                                rgba[at + 2] = (byte) argb;
                                rgba[at + 3] = (byte) (argb >>> 24);
                            } else {
                                boolean gray = type == 0 || type == 4;
                                rgba[at] = (byte) raster.getSample(x, y, 0);
                                rgba[at + 1] = (byte) raster.getSample(x, y, gray ? 0 : 1);
                                rgba[at + 2] = (byte) raster.getSample(x, y, gray ? 0 : 2);
                                rgba[at + 3] =
                                        (byte)
                                                (model.hasAlpha()
                                                        ? raster.getSample(
                                                                x, y, raster.getNumBands() - 1)
                                                        : 255);
                            }
                        }
                    return new Evidence.Pixels(w, h, rgba);
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("PNG decode failed", e);
        }
    }

    public byte[] encode(Evidence.Pixels pixels) {
        try {
            var image =
                    new BufferedImage(pixels.width(), pixels.height(), BufferedImage.TYPE_INT_ARGB);
            var rgba = pixels.rgba();
            for (int y = 0; y < pixels.height(); y++)
                for (int x = 0; x < pixels.width(); x++) {
                    int at = (y * pixels.width() + x) * 4;
                    int argb =
                            Byte.toUnsignedInt(rgba[at + 3]) << 24
                                    | Byte.toUnsignedInt(rgba[at]) << 16
                                    | Byte.toUnsignedInt(rgba[at + 1]) << 8
                                    | Byte.toUnsignedInt(rgba[at + 2]);
                    image.setRGB(x, y, argb);
                }
            var out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("PNG encode failed", e);
        }
    }
}
