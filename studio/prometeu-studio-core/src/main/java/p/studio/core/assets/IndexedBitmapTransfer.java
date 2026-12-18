package p.studio.core.assets;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import p.studio.api.assets.ImageLibrary;

/** Reconciles a whole-image RGBA result with an indexed source without losing duplicate indices. */
public final class IndexedBitmapTransfer {
    private IndexedBitmapTransfer() {}

    public static ImageLibrary.Bitmap reconcile(
            int frame, ImageLibrary.Bitmap source, List<List<String>> rgbaRows) {
        if (source.schemaVersion() != 1
                || source.width() <= 0
                || source.height() <= 0
                || source.rows().size() != source.height()
                || rgbaRows.size() != source.height())
            throw new IllegalArgumentException("Frame " + frame + ": incompatible dimensions");
        var indexByColor = new HashMap<String, Integer>();
        for (int i = 0; i < source.rgba8888().size(); i++) {
            String color = source.rgba8888().get(i);
            if (!color.matches("[0-9A-F]{8}"))
                throw new IllegalArgumentException("Invalid source palette");
            indexByColor.merge(color, i, (first, duplicate) -> -1);
        }
        var rows = new ArrayList<List<Integer>>();
        for (int y = 0; y < source.height(); y++) {
            var oldRow = source.rows().get(y);
            var newRow = rgbaRows.get(y);
            if (oldRow.size() != source.width() || newRow.size() != source.width())
                throw new IllegalArgumentException("Frame " + frame + ": invalid row " + y);
            var result = new ArrayList<Integer>();
            for (int x = 0; x < source.width(); x++) {
                int oldIndex = oldRow.get(x);
                if (oldIndex < 0 || oldIndex >= source.rgba8888().size())
                    throw new IllegalArgumentException(
                            "Frame " + frame + ": invalid source index at (" + x + ", " + y + ")");
                String color = newRow.get(x);
                if (source.rgba8888().get(oldIndex).equals(color)) {
                    result.add(oldIndex);
                    continue;
                }
                Integer index = indexByColor.get(color);
                if (index == null || index < 0)
                    throw new IllegalArgumentException(
                            "Frame "
                                    + frame
                                    + ": "
                                    + (index == null
                                            ? "color outside palette"
                                            : "ambiguous palette color")
                                    + " at ("
                                    + x
                                    + ", "
                                    + y
                                    + ")");
                result.add(index);
            }
            rows.add(result);
        }
        return new ImageLibrary.Bitmap(1, source.width(), source.height(), source.rgba8888(), rows);
    }
}
