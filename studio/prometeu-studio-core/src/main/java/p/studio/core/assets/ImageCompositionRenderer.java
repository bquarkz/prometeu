package p.studio.core.assets;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import p.studio.api.assets.ImageComposition;
import p.studio.api.assets.ImageLibrary;

/** Materializes simple indexed layers without matching colours back to indices. */
public final class ImageCompositionRenderer {
    private ImageCompositionRenderer() {}

    public static List<ImageLibrary.Bitmap> render(ImageComposition composition) {
        Objects.requireNonNull(composition);
        int width = composition.width(), height = composition.height();
        var palette = composition.palette();
        if (width <= 0 || height <= 0 || (long) width * height > 16_777_216L)
            throw new IllegalArgumentException("Invalid composition dimensions");
        if (palette.isEmpty()
                || composition.transparentIndex() < 0
                || composition.transparentIndex() >= palette.size())
            throw new IllegalArgumentException("A valid background palette index is required");
        for (String rgba : palette) {
            if (rgba == null || !rgba.matches("[0-9A-F]{8}"))
                throw new IllegalArgumentException("Invalid RGBA palette");
        }
        if (!palette.get(composition.transparentIndex()).endsWith("00")
                && palette.stream().anyMatch(color -> color.endsWith("00")))
            throw new IllegalArgumentException(
                    "Background index must be transparent when the palette contains transparency");
        if (!palette.get(composition.transparentIndex()).endsWith("00")
                && !palette.get(composition.transparentIndex()).endsWith("FF"))
            throw new IllegalArgumentException("Background index must have binary alpha");
        if (composition.frames().isEmpty())
            throw new IllegalArgumentException("At least one frame is required");
        var output = new ArrayList<ImageLibrary.Bitmap>();
        for (int frameIndex = 0; frameIndex < composition.frames().size(); frameIndex++) {
            var frame = composition.frames().get(frameIndex);
            if (frame.durationMs() <= 0)
                throw new IllegalArgumentException(
                        "Frame " + frameIndex + ": positive duration required");
            var rows = new ArrayList<List<Integer>>(height);
            var covered = new BitSet(width * height);
            for (int y = 0; y < height; y++)
                rows.add(
                        new ArrayList<>(
                                Collections.nCopies(width, composition.transparentIndex())));
            for (var layer : frame.layers()) {
                var bitmap = Objects.requireNonNull(layer.bitmap());
                if (bitmap.schemaVersion() != 1
                        || bitmap.width() <= 0
                        || bitmap.height() <= 0
                        || !bitmap.rgba8888().equals(palette)
                        || bitmap.rows().size() != bitmap.height())
                    throw new IllegalArgumentException(
                            "Frame " + frameIndex + ": incompatible layer bitmap or palette");
                for (int y = 0; y < bitmap.height(); y++) {
                    var row = bitmap.rows().get(y);
                    if (row.size() != bitmap.width())
                        throw new IllegalArgumentException(
                                "Frame " + frameIndex + ": invalid row " + y);
                    for (int x = 0; x < bitmap.width(); x++) {
                        int index = row.get(x);
                        if (index < 0 || index >= palette.size())
                            throw new IllegalArgumentException(
                                    "Frame "
                                            + frameIndex
                                            + ": invalid index at ("
                                            + x
                                            + ", "
                                            + y
                                            + ")");
                        String alpha = palette.get(index).substring(6);
                        if (!alpha.equals("00") && !alpha.equals("FF"))
                            throw new IllegalArgumentException(
                                    "Frame "
                                            + frameIndex
                                            + ": partial alpha at ("
                                            + x
                                            + ", "
                                            + y
                                            + "); use binary transparency");
                        long destX = (long) layer.x() + x, destY = (long) layer.y() + y;
                        if (destX >= 0 && destX < width && destY >= 0 && destY < height) {
                            int position = (int) destY * width + (int) destX;
                            // The first layer establishes even transparent indices. Later
                            // transparent pixels leave the already composed pixel intact.
                            if (alpha.equals("FF") || !covered.get(position))
                                rows.get((int) destY).set((int) destX, index);
                            covered.set(position);
                        }
                    }
                }
            }
            output.add(new ImageLibrary.Bitmap(1, width, height, palette, rows));
        }
        return List.copyOf(output);
    }
}
